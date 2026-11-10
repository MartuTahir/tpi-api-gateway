package ar.edu.utn.frc.tup.p4.apigateway.filters;

import ar.edu.utn.frc.tup.p4.apigateway.config.AllowlistRouteLocator;
import ar.edu.utn.frc.tup.p4.apigateway.loadbalancer.VariantLanes;
import ar.edu.utn.frc.tup.p4.apigateway.routing.AssessmentTransportRoutes;
import ar.edu.utn.frc.tup.p4.apigateway.routing.TeacherGitRoutes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.PrematureCloseException;

/**
 * Retries once an idempotent request whose pooled upstream connection turned
 * out to be dead.
 *
 * <p>An upstream (or a NAT between us and it) can close an idle keep-alive
 * connection without the gateway noticing. The next request that reuses it
 * fails with {@link PrematureCloseException}. Reactor Netty only retries that
 * by itself when no request bytes were written, which is not the case here.
 */
// Why a filter of its own and not the default Retry filter: Retry sits OUTSIDE
// the per-destination CircuitBreaker, and the breaker turns every error into
// its fallback 503, so Retry never sees the exception (the same reason it
// cannot react to a 503). This filter is a GlobalFilter ordered after the
// route filters, so it runs INSIDE the breaker: when the second attempt works
// the breaker records a success and the first, spurious failure never counts.
// When the second attempt fails too the destination really is unhealthy, and
// that failure is counted as usual.
// Only GET and HEAD: they carry no body, so the exchange can be re-run
// safely, and they are idempotent. A POST that died mid-flight may have been
// processed already; retrying it is the caller's decision, not ours.
// The rationale above needs more than the 6-line comment cap.
@SuppressWarnings({"PMD.CommentSize", "PMD.AtLeastOneConstructor"})
@Component
@ConditionalOnProperty(prefix = "gateway.upstream-retry", name = "enabled", havingValue = "true",
        matchIfMissing = true)
public class StaleConnectionRetryFilter implements GlobalFilter, Ordered {

    /** Position of this filter: after the bulkhead and the variant header, before routing. */
    public static final int ORDER = 100;

    /** Logger for retried requests. */
    private static final Logger LOG = LoggerFactory.getLogger(StaleConnectionRetryFilter.class);

    /**
     * Re-runs the rest of the chain once when a GET or HEAD fails on a closed connection.
     * Subclasses that override must keep it limited to idempotent, body-less requests.
     *
     * @param exchange the current exchange
     * @param chain the remaining filter chain
     * @return completion of the filtered exchange
     */
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        if (!isRetryable(exchange)) {
            return chain.filter(exchange);
        }
        return chain.filter(exchange).onErrorResume(
                error -> isStaleConnection(error) && !exchange.getResponse().isCommitted(),
                error -> {
                    LOG.warn("UPSTREAM_STALE_CONNECTION_RETRY method={} path={} cause={}",
                            exchange.getRequest().getMethod(),
                            exchange.getRequest().getPath().value(),
                            error.getClass().getSimpleName());
                    // NettyRoutingFilter marks the exchange as routed before it
                    // connects and skips routing when the mark is present, so
                    // without the reset the retry never leaves the gateway and
                    // the client gets an empty 200. Same reset as the Retry filter.
                    return Mono.defer(() -> {
                        ServerWebExchangeUtils.reset(exchange);
                        return chain.filter(exchange);
                    });
                });
    }

    /**
     * Tells whether a request may be re-run: idempotent, body-less, and not a
     * long-lived or streaming transport.
     *
     * @param exchange the current exchange
     * @return {@code true} for a plain GET or HEAD on an ordinary route
     */
    private static boolean isRetryable(ServerWebExchange exchange) {
        HttpMethod method = exchange.getRequest().getMethod();
        if (!HttpMethod.GET.equals(method) && !HttpMethod.HEAD.equals(method)) {
            return false;
        }
        if (exchange.getRequest().getHeaders().containsHeader(HttpHeaders.UPGRADE)) {
            return false;
        }
        Route route = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
        if (route == null) {
            return false;
        }
        return !route.getMetadata().containsKey(AssessmentTransportRoutes.METADATA_KEY)
                && !AllowlistRouteLocator.WS_LANE.equals(route.getMetadata().get(VariantLanes.METADATA_KEY))
                && !TeacherGitRoutes.GIT.equals(TeacherGitRoutes.profile(exchange));
    }

    /**
     * Tells whether an error, or any of its causes, is a connection closed before the response.
     *
     * @param error the failure raised by the upstream call
     * @return {@code true} when it is a {@link PrematureCloseException}
     */
    static boolean isStaleConnection(Throwable error) {
        for (Throwable current = error; current != null; current = current.getCause()) {
            if (current instanceof PrematureCloseException) {
                return true;
            }
        }
        return false;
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
