package ar.edu.utn.frc.tup.p4.apigateway.ratelimit;

import org.springframework.web.server.ServerWebExchange;

/**
 * Resolves a stable rate-limit key from a gateway exchange.
 */
public interface RateLimitKeyResolver {

    /**
     * Resolves the value identified by the configured key type.
     *
     * @param exchange current server exchange
     * @param keyType configured key type to resolve
     * @return value used to identify the rate-limit bucket
     */
    String resolve(ServerWebExchange exchange, String keyType);
}
