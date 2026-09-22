package ar.edu.utn.frc.tup.p4.apigateway.ratelimit;

/**
 * Token-bucket rate limiter keyed by a caller identifier.
 */
public interface TokenBucket {

    /**
     * Consumes one token from the bucket for the given key.
     * @param key rate-limit key
     * @param capacity bucket capacity
     * @param refillPerMinute refill rate per minute
     * @return {@code true} when budget remains
     */
    boolean consume(String key, int capacity, int refillPerMinute);

    /**
     * Suggested wait before the next attempt for the given key.
     *
     * @param key rate-limit key
     * @return suggested wait duration
     */
    java.time.Duration suggestedWait(String key);
}
