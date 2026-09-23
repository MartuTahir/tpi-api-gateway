package ar.edu.utn.frc.tup.p4.apigateway.config.properties;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

/**
 * DEC-24: the Gateway limits by IP; auth/ limits by email.
 *
 * @param enabled whether rate limiting is globally active
 * @param expensiveRoutes list of routes with custom rate limit thresholds
 * @param trustedProxies list of trusted upstream proxy IP addresses
 */
@ConfigurationProperties(prefix = "gateway.rate-limit")
public record RateLimitProperties(boolean enabled,
                                  List<ExpensiveRoute> expensiveRoutes,
                                  List<String> trustedProxies) {

    /**
     * Rate limit configuration for a specific expensive route.
     *
     * @param path URL pattern for the expensive route
     * @param key rate limiting key identifier
     * @param capacity token bucket capacity
     * @param refillPerMinute token refill rate per minute
     */
    public record ExpensiveRoute(String path, String key, int capacity, int refillPerMinute) {
    }
}
