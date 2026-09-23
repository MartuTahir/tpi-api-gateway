package ar.edu.utn.frc.tup.p4.apigateway.ratelimit.impl;

import ar.edu.utn.frc.tup.p4.apigateway.ratelimit.TokenBucket;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * An in-memory bucket, per instance. A conscious decision: a distributed
 * limiter in Redis would add one write per request to the critical path, and
 * this limit is a flood guard - with N instances the real ceiling is
 * N × capacity, which is still a ceiling.
 */
// Stateless bean with nothing to inject: the cache is initialized in its field.
@SuppressWarnings("PMD.AtLeastOneConstructor")
@Component
public class InMemoryTokenBucket implements TokenBucket {

    /**
     * Maximum wait that is advertised: beyond that it is not a Retry-After,
     * it is a "come back tomorrow".
     */
    private static final Duration MAX_ADVERTISED_WAIT = Duration.ofSeconds(60);

    /** Minutes of inactivity after which a key's bucket is evicted. */
    private static final int EVICT_AFTER_ACCESS_MINUTES = 10;

    /** Upper bound on distinct keys (route|IP) tracked at once. */
    private static final long MAX_TRACKED_KEYS = 100_000;

    /** Nanoseconds in a minute, used to convert elapsed time into refill. */
    private static final double NANOS_PER_MINUTE = 60_000_000_000.0;

    /** Seconds in a minute, used to convert a refill rate into a wait time. */
    private static final long SECONDS_PER_MINUTE = 60;

    /** Tokens required for a request to be allowed through. */
    private static final double MIN_TOKENS_TO_ALLOW = 1;

    /**
     * With EVICTION: an entry per key (route|IP) that nobody cleans is a slow
     * leak — every distinct IP that ever hammers an expensive route lives
     * forever. 10 min without use or more than 100.000 keys and it is
     * evicted; the next request starts with a full bucket, which is right
     * for a key that has not been seen in 10 minutes.
     */
    private final Cache<String, State> buckets = Caffeine.newBuilder()
            .expireAfterAccess(Duration.ofMinutes(EVICT_AFTER_ACCESS_MINUTES))
            .maximumSize(MAX_TRACKED_KEYS)
            .build();

    private record State(double tokens, long lastNanos, int capacity, int refillPerMinute) { }

    /**
     * Consumes one token for {@code key} if available, refilling first from
     * elapsed time; overriding must keep the check-and-decrement atomic.
     * @param key bucket key (route|IP)
     * @param capacity maximum tokens the bucket can hold
     * @param refillPerMinute tokens restored per minute
     * @return {@code true} if a token was available and consumed
     */
    @Override
    public boolean consume(String key, int capacity, int refillPerMinute) {
        long now = System.nanoTime();
        // compute() can only return the new STATE, not whether the request was
        // allowed: the decision is captured separately, inside the same atomic
        // compute that decides the state, so it can't be lost across threads.
        boolean[] allowed = new boolean[1];
        buckets.asMap().compute(key, (k, previous) -> {
            double available = previous == null
                    ? capacity
                    : Math.min(capacity,
                        previous.tokens() + (now - previous.lastNanos()) / NANOS_PER_MINUTE * refillPerMinute);
            allowed[0] = available >= MIN_TOKENS_TO_ALLOW;
            return new State(allowed[0] ? available - 1 : available, now, capacity, refillPerMinute);
        });
        return allowed[0];
    }

    /**
     * How long until the next token, computed from the real refill — not a
     * fixed number. It is what the client reads in {@code Retry-After}.
     */
    @Override
    public Duration suggestedWait(String key) {
        State s = buckets.getIfPresent(key);
        if (s == null || s.refillPerMinute() <= 0) {
            return Duration.ZERO;
        }
        long elapsedNanos = Math.max(0, System.nanoTime() - s.lastNanos());
        double available = Math.min(s.capacity(),
                s.tokens() + elapsedNanos / NANOS_PER_MINUTE * s.refillPerMinute());
        if (available >= MIN_TOKENS_TO_ALLOW) {
            return Duration.ofSeconds(1);
        }
        long seconds = (long) Math.ceil((MIN_TOKENS_TO_ALLOW - available) / s.refillPerMinute() * SECONDS_PER_MINUTE);
        return Duration.ofSeconds(Math.min(Math.max(seconds, 1), MAX_ADVERTISED_WAIT.toSeconds()));
    }
}
