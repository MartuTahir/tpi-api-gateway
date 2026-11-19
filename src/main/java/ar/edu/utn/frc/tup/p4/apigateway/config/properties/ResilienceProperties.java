package ar.edu.utn.frc.tup.p4.apigateway.config.properties;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

/**
 * Resilience thresholds, tuned via env vars instead of a rebuild.
 *
 * @param breakerSlidingWindowSize breaker sliding window size (RF-NFR-03)
 * @param breakerFailureRateThreshold failure rate percentage that opens it
 * @param breakerWaitOpen wait before probing again after the breaker opens
 * @param breakerHalfOpenCalls calls allowed through while half-open
 * @param timeLimiterTimeout per-call timeout enforced downstream
 * @param assetsTimeout users-service public asset response deadline
 * @param wsTimeout chat WebSocket breaker deadline, long enough for a socket
 * @param wsRouteEnabled whether the dedicated chat WebSocket route is generated
 * @param bulkheadRetryAfter Retry-After when the bulkhead rejects a call
 * @param fallbackRetryAfter Retry-After advertised by the fallback response
 */
// 10 components need 10 @param tags; the 6-line Javadoc cap cannot fit them.
@SuppressWarnings("PMD.CommentSize")
@Validated
@ConfigurationProperties(prefix = "gateway.resilience")
public record ResilienceProperties(@Positive int breakerSlidingWindowSize,
                                   @Positive @Max(MAX_FAILURE_RATE_THRESHOLD) int breakerFailureRateThreshold,
                                   Duration breakerWaitOpen,
                                   @Positive int breakerHalfOpenCalls,
                                   @NotNull Duration timeLimiterTimeout,
                                   @NotNull Duration assetsTimeout,
                                   @NotNull Duration wsTimeout,
                                   boolean wsRouteEnabled,
                                   Duration bulkheadRetryAfter,
                                   Duration fallbackRetryAfter) {

    /** Default timeout applied to non-asset routes. */
    public static final Duration DEFAULT_TIME_LIMITER_TIMEOUT = Duration.ofSeconds(3);

    /** Default timeout applied to public content-addressed assets. */
    public static final Duration DEFAULT_ASSETS_TIMEOUT = Duration.ofSeconds(30);

    // The resilience thresholds, in CONFIG and not in code. Calibrating for
    // load (RF-NFR-03, 120 concurrent) is changing env and recreating the
    // gateway, not a PR with a rebuild: BULKHEAD_MAX_CONCURRENT=1 docker
    // compose up -d api-gateway is the way to check that the bulkhead is
    // alive.

    /** Upper bound accepted for {@link #breakerFailureRateThreshold}: a percentage. */
    private static final int MAX_FAILURE_RATE_THRESHOLD = 100;

    /**
     * Rejects an asset deadline shorter than the default route deadline.
     *
     * @param breakerSlidingWindowSize breaker sliding window size
     * @param breakerFailureRateThreshold failure rate percentage
     * @param breakerWaitOpen wait before probing after opening
     * @param breakerHalfOpenCalls calls allowed while half-open
     * @param timeLimiterTimeout default per-route timeout
     * @param assetsTimeout asset-route timeout
     * @param wsTimeout chat WebSocket breaker timeout
     * @param wsRouteEnabled whether the dedicated chat WebSocket route is generated
     * @param bulkheadRetryAfter Retry-After for bulkhead rejection
     * @param fallbackRetryAfter Retry-After for fallback responses
     */
    public ResilienceProperties {
        if (timeLimiterTimeout != null && assetsTimeout != null
                && assetsTimeout.compareTo(timeLimiterTimeout) < 0) {
            throw new IllegalArgumentException("gateway.resilience.assets-timeout must be greater than or equal to "
                    + "gateway.resilience.time-limiter-timeout");
        }
    }
}
