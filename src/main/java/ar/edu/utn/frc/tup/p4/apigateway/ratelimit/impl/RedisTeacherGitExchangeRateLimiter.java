package ar.edu.utn.frc.tup.p4.apigateway.ratelimit.impl;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.TeacherGitExchangeRateLimitProperties;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.List;

/**
 * Fleet-wide fixed-window budget for the one-use bootstrap exchange. The
 * counters live in the shared Redis, so every gateway replica sees the same
 * per-source and global budget. Keys carry only the verified source address
 * and fixed namespace, never a token, bootstrap or credential.
 */
@Component
public final class RedisTeacherGitExchangeRateLimiter {

    /**
     * Atomic fixed-window counter. It returns {@code 1:0} when the attempt is
     * admitted, or {@code 0:<ttl-ms>} when the source or global budget is
     * already exhausted. The whole read-check-increment belongs to one script.
     */
    private static final String LUA = """
            local source = tonumber(redis.call('GET', KEYS[1]) or '0')
            local global = tonumber(redis.call('GET', KEYS[2]) or '0')
            local maxSource = tonumber(ARGV[1])
            local maxGlobal = tonumber(ARGV[2])
            local window = tonumber(ARGV[3])
            if source >= maxSource or global >= maxGlobal then
              local sourceTtl = redis.call('PTTL', KEYS[1])
              local globalTtl = redis.call('PTTL', KEYS[2])
              local ttl = sourceTtl
              if globalTtl > ttl then ttl = globalTtl end
              if ttl < 1 then ttl = window end
              return '0:' .. ttl
            end
            local sourceCount = redis.call('INCR', KEYS[1])
            if sourceCount == 1 then redis.call('PEXPIRE', KEYS[1], window) end
            local globalCount = redis.call('INCR', KEYS[2])
            if globalCount == 1 then redis.call('PEXPIRE', KEYS[2], window) end
            return '1:0'
            """;

    /** Expected script reply field count. */
    private static final int REPLY_PARTS = 2;

    /** Script wrapper and return type. */
    private static final DefaultRedisScript<String> SCRIPT = new DefaultRedisScript<>(LUA, String.class);

    /** Shared namespace; the hash tag keeps both keys in one cluster slot. */
    private static final String SOURCE_KEY = "gateway:teacher-git:exchange:{budget}:source:";

    /** Global counter key in the same namespace and cluster slot. */
    private static final String GLOBAL_KEY = "gateway:teacher-git:exchange:{budget}:global";

    /** Reactive Redis client shared with the rest of the gateway. */
    private final ReactiveStringRedisTemplate redis;

    /** Configured budgets, window, timeout and advertised delay. */
    private final TeacherGitExchangeRateLimitProperties properties;

    /** Result of one atomic budget attempt. */
    public enum Outcome {

        /** The attempt fits the source and global budgets. */
        ALLOWED,

        /** At least one budget is exhausted. */
        LIMITED,

        /** Redis could not answer inside the deadline: fail closed. */
        UNAVAILABLE
    }

    /**
     * One budget decision.
     *
     * @param outcome allowed, limited or unavailable
     * @param retryAfter delay to advertise, meaningful for limited and unavailable
     */
    public record Decision(Outcome outcome, Duration retryAfter) {
    }

    /**
     * Creates the fleet-wide exchange limiter.
     *
     * @param redisTemplate reactive Redis client
     * @param rateLimitProperties configured budgets and deadlines
     */
    public RedisTeacherGitExchangeRateLimiter(ReactiveStringRedisTemplate redisTemplate,
                                              TeacherGitExchangeRateLimitProperties rateLimitProperties) {
        this.redis = redisTemplate;
        this.properties = rateLimitProperties;
    }

    /**
     * Consumes one exchange attempt from the source and global budgets.
     *
     * @param source verified caller address; never a token or credential
     * @return the decision, with {@code UNAVAILABLE} on any Redis failure or timeout
     */
    public Mono<Decision> acquire(String source) {
        List<String> keys = List.of(SOURCE_KEY + source, GLOBAL_KEY);
        List<String> arguments = List.of(
                String.valueOf(properties.maxAttemptsPerSource()),
                String.valueOf(properties.maxAttemptsGlobal()),
                String.valueOf(properties.window().toMillis()));
        return redis.execute(SCRIPT, keys, arguments)
                .next()
                .map(this::decode)
                .defaultIfEmpty(unavailable())
                .timeout(properties.redisTimeout())
                .onErrorResume(error -> Mono.just(unavailable()));
    }

    private Decision decode(String result) {
        if (result == null) {
            return unavailable();
        }
        String[] parts = result.split(":", REPLY_PARTS);
        if (parts.length != REPLY_PARTS) {
            return unavailable();
        }
        try {
            long value = Long.parseLong(parts[1]);
            if ("1".equals(parts[0]) && value == 0) {
                return new Decision(Outcome.ALLOWED, Duration.ZERO);
            }
            return "0".equals(parts[0]) && value > 0
                    ? new Decision(Outcome.LIMITED, Duration.ofMillis(value)) : unavailable();
        } catch (NumberFormatException malformed) {
            return unavailable();
        }
    }

    private Decision unavailable() {
        return new Decision(Outcome.UNAVAILABLE, properties.retryAfter());
    }
}
