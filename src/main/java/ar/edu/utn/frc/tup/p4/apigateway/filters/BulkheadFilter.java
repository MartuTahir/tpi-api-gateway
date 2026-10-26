package ar.edu.utn.frc.tup.p4.apigateway.filters;

import ar.edu.utn.frc.tup.p4.apigateway.config.AllowlistRouteLocator;
import ar.edu.utn.frc.tup.p4.apigateway.config.properties.BulkheadProperties;
import ar.edu.utn.frc.tup.p4.apigateway.config.properties.ResilienceProperties;
import ar.edu.utn.frc.tup.p4.apigateway.routing.AssessmentTransportRoutes;
import ar.edu.utn.frc.tup.p4.apigateway.routing.TeacherGitRoutes;
import ar.edu.utn.frc.tup.p4.apigateway.constants.GatewayErrorCode;
import ar.edu.utn.frc.tup.p4.apigateway.loadbalancer.VariantLanes;
import ar.edu.utn.frc.tup.p4.apigateway.web.ProblemWriter;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.reactor.bulkhead.operator.BulkheadOperator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.Locale;

/**
 * Pipeline step 10: per-destination bulkhead (DEC-42).
 * Isolates slow services so one outage does not exhaust shared capacity.
 * Runs after routing; rejects with 503 and Retry-After like the breaker.
 */
// One of the resilience layers of the manifest (rate limit, bulkhead, timeout,
// retry, circuit breaker, fallback). Each layer covers a different failure and
// that is why they all run. Actual order: retry and the breaker are route
// filters (order 1), so they run OUTSIDE this GlobalFilter (order 90).
// One semaphore per destination lane: with a single shared pool, a slow
// destination takes everyone else down with it - a Cursos problem becomes
// a login outage. It runs after routing (like ServiceAudienceFilter)
// because the destination is only known there. The lane suffix keeps the
// W2 variant lane from eating the stable lane's permits.
@Component
public class BulkheadFilter implements GlobalFilter, Ordered {

    /** Position of this filter in the gateway pipeline. */
    public static final int ORDER = 90;

    /** Idle time after which a destination's bulkhead is evicted. */
    private static final Duration IDLE_EVICTION = Duration.ofMinutes(10);

    /** Upper bound on the number of destinations kept in memory. */
    private static final int MAX_DESTINATIONS = 1000;

    /** Logger for bulkhead saturation events. */
    private static final Logger LOG = LoggerFactory.getLogger(BulkheadFilter.class);

    /** Bulkhead thresholds from configuration. */
    private final BulkheadProperties props;

    /** Shared resilience settings (Retry-After on saturation). */
    private final ResilienceProperties resilience;

    /** Writes the 503 rejection on saturation. */
    private final ProblemWriter problems;

    // Without eviction every serviceId that ever receives traffic is an
    // eternal entry: as the allowlist grows, the map only grows. 10 min
    // without use or more than 1000 destinations (well above the real number)
    // evicts it; the next request recreates it.
    /**
     * One bulkhead per destination, with eviction after idle time or size cap.
     * Evicting with permits in flight is safe: the in-flight Mono keeps its ref.
     */
    private final Cache<String, Bulkhead> byDestination = Caffeine.newBuilder()
            .expireAfterAccess(IDLE_EVICTION)
            .maximumSize(MAX_DESTINATIONS)
            .build();

    /**
     * Creates the filter with bulkhead and resilience settings.
     *
     * @param bulkheadProperties per-destination bulkhead thresholds
     * @param resilienceProperties shared resilience settings
     * @param problemWriter writer of the 503 problem response
     */
    public BulkheadFilter(BulkheadProperties bulkheadProperties,
                          ResilienceProperties resilienceProperties,
                          ProblemWriter problemWriter) {
        this.props = bulkheadProperties;
        this.resilience = resilienceProperties;
        this.problems = problemWriter;
    }

    /**
     * Limits concurrency per destination; returns 503 when the bulkhead is full.
     * Subclasses that override must keep the per-destination isolation.
     *
     * @param exchange the current exchange
     * @param chain the remaining filter chain
     * @return completion of the filtered exchange
     */
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        if (isSpecialTransport(exchange)) {
            return chain.filter(exchange);
        }
        if (!props.enabled()) {
            return chain.filter(exchange);
        }

        Route route = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
        if (route == null || route.getUri().getHost() == null) {
            // No resolved destination means nothing to limit. That is not a
            // reason to reject: the request can still be the JWKS or the
            // fallback.
            return chain.filter(exchange);
        }
        String destination = route.getUri().getHost().toLowerCase(Locale.ROOT);
        String bulkheadKey = bulkheadKey(route, destination);
        int maxConcurrentCalls = maxConcurrentCallsFor(route, props);

        return chain.filter(exchange)
                .transformDeferred(BulkheadOperator.of(bulkheadFor(bulkheadKey, maxConcurrentCalls)))
                // Same 503 + Retry-After as the breaker's fallback: for the
                // client, "the destination cannot serve you now" is the same
                // situation, whichever layer it comes from.
                .onErrorResume(BulkheadFullException.class, e -> {
                    LOG.warn("BULKHEAD_FULL destination={} maxConcurrentCalls={}",
                            bulkheadKey, maxConcurrentCalls);
                    return problems.withRetryAfter(exchange, GatewayErrorCode.SERVICE_UNAVAILABLE,
                            "Service unavailable",
                            "The service '" + destination + "' is saturated. Retry in a few seconds.",
                            resilience.bulkheadRetryAfter());
                });
    }

    private boolean isSpecialTransport(ServerWebExchange exchange) {
        Route route = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
        return route != null && (route.getMetadata().containsKey(AssessmentTransportRoutes.METADATA_KEY)
                || TeacherGitRoutes.GIT.equals(TeacherGitRoutes.profile(exchange)));
    }

    /**
     * Returns the bulkhead key: destination, plus a lane suffix on the variant
     * or chat WebSocket lane.
     * @param route the resolved route
     * @param destination lower-case destination host
     * @return the bulkhead key of this route
     */
    static String bulkheadKey(Route route, String destination) {
        Object lane = route.getMetadata().get(VariantLanes.METADATA_KEY);
        return lane == null ? destination : destination + "." + lane;
    }

    /**
     * Returns the concurrency limit of the route lane: the chat WebSocket lane
     * has its own limit, every other route keeps the per-destination limit.
     *
     * @param route the resolved route
     * @param props bulkhead thresholds from configuration
     * @return the maximum concurrent calls for this route
     */
    static int maxConcurrentCallsFor(Route route, BulkheadProperties props) {
        return isWebSocketLane(route) ? props.wsMaxConcurrentCalls() : props.maxConcurrentCalls();
    }

    /**
     * Tells whether the route is the dedicated chat WebSocket lane.
     *
     * @param route the resolved route
     * @return {@code true} when the route metadata marks the WebSocket lane
     */
    private static boolean isWebSocketLane(Route route) {
        return AllowlistRouteLocator.WS_LANE.equals(route.getMetadata().get(VariantLanes.METADATA_KEY));
    }

    /**
     * Returns the bulkhead for the key, creating it on first use.
     *
     * @param bulkheadKey the routed destination lane
     * @param maxConcurrentCalls the lane concurrency limit
     * @return the bulkhead for that key
     */
    private Bulkhead bulkheadFor(String bulkheadKey, int maxConcurrentCalls) {
        return byDestination.get(bulkheadKey, id -> Bulkhead.of(id, BulkheadConfig.custom()
                .maxConcurrentCalls(maxConcurrentCalls)
                .maxWaitDuration(props.maxWait() == null ? Duration.ZERO : props.maxWait())
                .build()));
    }

    /**
     * Returns this filter's position in the gateway pipeline.
     *
     * @return the order constant
     */
    @Override
    public int getOrder() {
        return ORDER;
    }
}
