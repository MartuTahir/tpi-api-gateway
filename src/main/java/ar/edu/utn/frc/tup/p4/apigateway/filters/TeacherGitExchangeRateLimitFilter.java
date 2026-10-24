package ar.edu.utn.frc.tup.p4.apigateway.filters;

import ar.edu.utn.frc.tup.p4.apigateway.constants.GatewayErrorCode;
import ar.edu.utn.frc.tup.p4.apigateway.ratelimit.impl.RedisTeacherGitExchangeRateLimiter;
import ar.edu.utn.frc.tup.p4.apigateway.routing.ClientAddressResolver;
import ar.edu.utn.frc.tup.p4.apigateway.routing.TeacherGitRouteMatcher;
import ar.edu.utn.frc.tup.p4.apigateway.web.ProblemWriter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * Applies the fleet-wide bootstrap exchange budget before the request can
 * reach practical-challenge. The source is the address already normalized by
 * the trusted-proxy policy for every practical-challenge route.
 */
@Component
public final class TeacherGitExchangeRateLimitFilter implements GlobalFilter, Ordered {

    /** Logger records the decision, never the source, body or credential. */
    private static final Logger LOG = LoggerFactory.getLogger(TeacherGitExchangeRateLimitFilter.class);

    /** Runs before the existing per-process expensive-route limiter. */
    private static final int FILTER_ORDER = 79;

    /** Fleet-wide Redis budget. */
    private final RedisTeacherGitExchangeRateLimiter limiter;

    /** Resolves the verified source when the capture filter did not run. */
    private final ClientAddressResolver addressResolver;

    /** Writes the 429 and fail-closed 503 responses. */
    private final ProblemWriter problems;

    /**
     * Creates the exchange limiter filter.
     *
     * @param exchangeLimiter fleet-wide Redis budget
     * @param clientAddressResolver trusted caller address resolver
     * @param problemWriter writer of the rejections
     */
    public TeacherGitExchangeRateLimitFilter(RedisTeacherGitExchangeRateLimiter exchangeLimiter,
                                             ClientAddressResolver clientAddressResolver,
                                             ProblemWriter problemWriter) {
        this.limiter = exchangeLimiter;
        this.addressResolver = clientAddressResolver;
        this.problems = problemWriter;
    }

    /**
     * Consumes one budget attempt for the exact exchange path only.
     *
     * @param exchange current gateway exchange
     * @param chain remaining gateway filter chain
     * @return completion of the admitted request or rejection response
     */
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        if (!TeacherGitRouteMatcher.isExchange(exchange)) {
            return chain.filter(exchange);
        }
        return limiter.acquire(source(exchange))
                .flatMap(decision -> switch (decision.outcome()) {
                    case ALLOWED -> chain.filter(exchange);
                    case LIMITED -> {
                        LOG.warn("TEACHER_GIT_EXCHANGE_LIMITED");
                        yield problems.withRetryAfter(exchange, GatewayErrorCode.GATEWAY_RATE_LIMITED,
                                "Too many attempts", "Request limit exceeded. Try again later.",
                                decision.retryAfter());
                    }
                    case UNAVAILABLE -> {
                        LOG.error("TEACHER_GIT_EXCHANGE_BUDGET_UNAVAILABLE");
                        yield problems.withRetryAfter(exchange, GatewayErrorCode.SERVICE_UNAVAILABLE,
                                "Service temporarily unavailable",
                                "Try again in a few seconds.", decision.retryAfter());
                    }
                });
    }

    private String source(ServerWebExchange exchange) {
        Object captured = exchange.getAttribute(CallerAddressFilter.CALLER_ADDRESS_ATTRIBUTE);
        return captured instanceof String value ? value : addressResolver.resolve(exchange);
    }

    /**
     * Returns the filter position before the per-process expensive-route limiter.
     *
     * @return global filter order
     */
    @Override
    public int getOrder() {
        return FILTER_ORDER;
    }
}
