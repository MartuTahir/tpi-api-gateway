package ar.edu.utn.frc.tup.p4.apigateway.filters;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.concurrent.TimeUnit;

/**
 * Pipeline step 3 - {@code @Order(20)}. Never logs bodies, tokens, the
 * Authorization header or the {@code /auth/token} clientSecret — a token in
 * the log is a stolen token. The trace id is not logged by hand: it comes
 * from {@code logback-spring.xml}'s pattern.
 */
@Component
// A stateless filter: there is nothing to initialise, so PMD asking for an
// explicit constructor cannot be satisfied — an empty one trips
// UnnecessaryConstructor instead.
@SuppressWarnings("PMD.AtLeastOneConstructor")
public class LoggingFilter implements GlobalFilter, Ordered {

    /** Position of this filter in the gateway pipeline. */
    public static final int ORDER = 20;

    /** Logger for each request's method, path, status and latency. */
    private static final Logger LOG = LoggerFactory.getLogger(LoggingFilter.class);

    /**
     * Logs the method, path, response status and latency of every request.
     *
     * @param exchange the current server exchange
     * @param chain the rest of the filter chain
     * @return the completion of the request handling
     */
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        long start = System.nanoTime();
        var req = exchange.getRequest();

        return chain.filter(exchange).doFinally(signal -> {
            var status = exchange.getResponse().getStatusCode();
            LOG.info("{} {} -> {} ({} ms)",
                    req.getMethod(), req.getPath().value(),
                    status == null ? "-" : status.value(),
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
        });
    }

    /**
     * @return {@value #ORDER}, this filter's position in the gateway pipeline
     */
    @Override
    public int getOrder() {
        return ORDER;
    }
}
