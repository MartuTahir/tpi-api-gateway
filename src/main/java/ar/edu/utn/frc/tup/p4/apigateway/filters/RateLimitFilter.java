package ar.edu.utn.frc.tup.p4.apigateway.filters;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.RateLimitProperties;
import ar.edu.utn.frc.tup.p4.apigateway.constants.ErrorTypes;
import ar.edu.utn.frc.tup.p4.apigateway.ratelimit.RateLimitKeyResolver;
import ar.edu.utn.frc.tup.p4.apigateway.ratelimit.TokenBucket;
import ar.edu.utn.frc.tup.p4.apigateway.web.ProblemDetails;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.PathContainer;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * Pipeline step 9 · @Order(8) · conditional.
 *
 * A no-op for every route that does not match `expensive-routes`. Startup FAILS
 * if an entry is configured with a threshold of 0: a route declared expensive
 * with zero budget rejects everything, which is worse than not configuring it.
 */
@Component
public class RateLimitFilter implements GlobalFilter, Ordered {

    /** Order of this filter in the gateway pipeline. */
    private static final int FILTER_ORDER = 80;
    /** Path matcher used to identify configured expensive routes. */
    private static final AntPathMatcher MATCHER = new AntPathMatcher();

    /** Rate-limit configuration. */
    private final RateLimitProperties props;
    /** Resolves the configured rate-limit key from an exchange. */
    private final RateLimitKeyResolver resolve;
    /** Stores and consumes tokens for each resolved rate-limit key. */
    private final TokenBucket bucket;

    /**
     * Creates a filter with its configuration, key resolver, and token bucket.
     *
     * @param rateLimitProperties rate-limit configuration
     * @param keyResolver resolver for configured key types
     * @param tokenBucket token storage and consumption service
     */
    public RateLimitFilter(RateLimitProperties rateLimitProperties,
                           RateLimitKeyResolver keyResolver,
                           TokenBucket tokenBucket) {
        this.props = rateLimitProperties;
        this.resolve = keyResolver;
        this.bucket = tokenBucket;
        validateThresholds();
    }

    private void validateThresholds() {
        if (props.expensiveRoutes() == null) {
            return;
        }
        props.expensiveRoutes().forEach(r -> {
            if (r.capacity() <= 0 || r.refillPerMinute() <= 0) {
                throw new IllegalStateException(
                        "Expensive route '" + r.path() + "' has a threshold of 0: it would reject "
                        + "everything. Configure capacity and refill-per-minute, or drop it from the list.");
            }
        });
    }

    /**
     * Applies rate limiting to configured expensive routes before continuing.
     *
     * @param exchange current server exchange
     * @param chain remaining gateway filter chain
     * @return completion signal for the request or rejection response
     */
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        if (!props.enabled() || props.expensiveRoutes() == null) {
            return chain.filter(exchange);
        }

        String path = normalizedPath(exchange);
        var match = props.expensiveRoutes().stream()
                .filter(r -> MATCHER.match(r.path(), path)).findFirst();
        if (match.isEmpty()) {
            return chain.filter(exchange);
        }

        var expensiveRoute = match.get();
        String key = expensiveRoute.path() + "|" + resolve.resolve(exchange, expensiveRoute.key());

        if (bucket.consume(key, expensiveRoute.capacity(), expensiveRoute.refillPerMinute())) {
            return chain.filter(exchange);
        }
        // DEC-24 - the SAME type auth/ returns for its per-e-mail limit.
        return ProblemDetails.withRetryAfter(exchange, HttpStatus.TOO_MANY_REQUESTS,
                ErrorTypes.TOO_MANY_ATTEMPTS, "Too many attempts",
                "Request limit exceeded. Try again later.",
                bucket.suggestedWait(key));
    }

    /**
     * Returns this filter's fixed position in the gateway pipeline.
     *
     * @return filter order value
     */
    @Override
    public int getOrder() {
        return FILTER_ORDER;
    }

    /**
     * Decoded path without empty segments, so a trailing slash, a doubled slash
     * or an encoded character cannot dodge a per-endpoint bucket.
     *
     * @param exchange current server exchange
     * @return the normalized request path
     */
    private static String normalizedPath(ServerWebExchange exchange) {
        StringBuilder path = new StringBuilder();
        for (PathContainer.Element element : exchange.getRequest().getPath().pathWithinApplication().elements()) {
            if (element instanceof PathContainer.PathSegment segment && !segment.valueToMatch().isEmpty()) {
                path.append('/').append(segment.valueToMatch());
            }
        }
        return path.isEmpty() ? "/" : path.toString();
    }
}
