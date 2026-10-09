package ar.edu.utn.frc.tup.p4.apigateway.config.properties;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Timeout and retry settings for uncached assessment revocation reads.
 *
 * @param readTimeout maximum duration of one Redis read
 * @param retryAfter advertised retry delay when Redis cannot be checked
 */
@ConfigurationProperties(prefix = "gateway.assessment")
public record AssessmentProperties(Duration readTimeout, Duration retryAfter) {

    /** Validates operational durations at application startup. */
    public AssessmentProperties {
        if (readTimeout == null || readTimeout.isZero() || readTimeout.isNegative()) {
            throw new IllegalArgumentException("Assessment read timeout must be positive");
        }
        if (retryAfter == null || retryAfter.compareTo(Duration.ofSeconds(1)) < 0) {
            throw new IllegalArgumentException("Assessment retry delay must be at least one second");
        }
    }
}
