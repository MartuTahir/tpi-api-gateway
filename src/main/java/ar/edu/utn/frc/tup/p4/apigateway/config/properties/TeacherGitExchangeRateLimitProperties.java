package ar.edu.utn.frc.tup.p4.apigateway.config.properties;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/**
 * Fleet-wide bootstrap exchange budget, stored in the Redis shared by every
 * gateway replica. It applies only to the exact teacher exchange path.
 *
 * @param maxAttemptsPerSource attempts one verified source may make inside the window
 * @param maxAttemptsGlobal attempts every source together may make inside the window
 * @param window fixed budget window
 * @param redisTimeout maximum duration of one Redis script call
 * @param retryAfter retry delay advertised when Redis is unavailable
 */
@SuppressWarnings("PMD.CommentSize")
@ConfigurationProperties(prefix = "gateway.teacher-git-exchange")
public record TeacherGitExchangeRateLimitProperties(
        @DefaultValue("10") int maxAttemptsPerSource,
        @DefaultValue("100") int maxAttemptsGlobal,
        @DefaultValue("1m") Duration window,
        @DefaultValue("2s") Duration redisTimeout,
        @DefaultValue("1m") Duration retryAfter) {

    /** Validates the budget settings at startup. */
    public TeacherGitExchangeRateLimitProperties {
        if (maxAttemptsPerSource <= 0) {
            throw new IllegalArgumentException(
                    "gateway.teacher-git-exchange.max-attempts-per-source must be at least 1");
        }
        if (maxAttemptsGlobal <= 0) {
            throw new IllegalArgumentException(
                    "gateway.teacher-git-exchange.max-attempts-global must be at least 1");
        }
        requirePositive(window, "window");
        requirePositive(redisTimeout, "redis-timeout");
        requirePositive(retryAfter, "retry-after");
    }

    private static void requirePositive(Duration value, String property) {
        if (value == null || value.compareTo(Duration.ofMillis(1)) < 0) {
            throw new IllegalArgumentException("gateway.teacher-git-exchange." + property + " must be at least 1ms");
        }
    }
}
