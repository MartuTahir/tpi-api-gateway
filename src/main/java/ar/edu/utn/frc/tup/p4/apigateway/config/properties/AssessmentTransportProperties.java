package ar.edu.utn.frc.tup.p4.apigateway.config.properties;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.AntPathMatcher;

import java.time.Duration;

/**
 * Per-process limits and transport deadlines for the assessment streaming routes.
 *
 * @param gitMaxConcurrent maximum concurrent Git transfers
 * @param gitHeaderTimeout Git upload and upstream response-header deadline
 * @param gitResponseIdleTimeout maximum quiet interval while writing the Git response
 * @param gitConnectTimeout connection establishment deadline for Git
 * @param sseEnabled whether the future AI/SSE route is active
 * @param ssePath configured private path for the future AI/SSE route
 * @param sseMaxConcurrent maximum concurrent AI/SSE responses
 * @param sseHeaderTimeout upstream response-header deadline for AI/SSE
 * @param sseResponseIdleTimeout maximum quiet interval while writing an AI/SSE response
 * @param sseConnectTimeout connection establishment deadline for AI/SSE
 * @param overloadRetryAfter retry delay advertised when a lane is full
 * @param unavailableRetryAfter retry delay advertised when the upstream cannot be reached
 * @param gitMaxDuration maximum total lifetime of a Git transfer
 * @param sseMaxDuration maximum total lifetime of an AI/SSE transfer
 */
@SuppressWarnings("PMD.CommentSize")
@ConfigurationProperties(prefix = "gateway.assessment-transport")
public record AssessmentTransportProperties(
        int gitMaxConcurrent,
        Duration gitHeaderTimeout,
        Duration gitResponseIdleTimeout,
        Duration gitConnectTimeout,
        boolean sseEnabled,
        String ssePath,
        int sseMaxConcurrent,
        Duration sseHeaderTimeout,
        Duration sseResponseIdleTimeout,
        Duration sseConnectTimeout,
        Duration overloadRetryAfter,
        Duration unavailableRetryAfter,
        @DefaultValue("30m") Duration gitMaxDuration,
        @DefaultValue("60m") Duration sseMaxDuration) {

    /** Smallest supported Git response-header deadline in seconds. */
    private static final int MIN_GIT_HEADER_TIMEOUT_SECONDS = 180;
    /** Largest timeout representable by Spring Cloud Gateway's integer metadata. */
    private static final long MAX_CONNECT_TIMEOUT_MILLIS = Integer.MAX_VALUE;
    /** Ant matcher used for overlap checks on the first path segment. */
    private static final AntPathMatcher PATH_MATCHER = new AntPathMatcher();
    /** Private path prefix shared by Git and the staged SSE profile. */
    private static final String PRIVATE_ASSESSMENT_PREFIX = "/api/practical-challenge/assessment/";

    /**
     * Rejects values which could silently remove the transport protections.
     */
    public AssessmentTransportProperties {
        if (gitMaxConcurrent <= 0) {
            throw new IllegalArgumentException("gateway.assessment-transport.git-max-concurrent must be positive");
        }
        requirePositive(gitHeaderTimeout, "git-header-timeout");
        if (gitHeaderTimeout.compareTo(Duration.ofSeconds(MIN_GIT_HEADER_TIMEOUT_SECONDS)) < 0) {
            throw new IllegalArgumentException("gateway.assessment-transport.git-header-timeout must be at least 180s");
        }
        requirePositive(gitResponseIdleTimeout, "git-response-idle-timeout");
        requirePositive(gitConnectTimeout, "git-connect-timeout");
        requireConnectTimeoutBounded(gitConnectTimeout, "git-connect-timeout");
        if (sseMaxConcurrent <= 0) {
            throw new IllegalArgumentException("gateway.assessment-transport.sse-max-concurrent must be positive");
        }
        requirePositive(sseHeaderTimeout, "sse-header-timeout");
        requirePositive(sseResponseIdleTimeout, "sse-response-idle-timeout");
        requirePositive(sseConnectTimeout, "sse-connect-timeout");
        requireConnectTimeoutBounded(sseConnectTimeout, "sse-connect-timeout");
        requirePositive(overloadRetryAfter, "overload-retry-after");
        requirePositive(unavailableRetryAfter, "unavailable-retry-after");
        requirePositive(gitMaxDuration, "git-max-duration");
        requirePositive(sseMaxDuration, "sse-max-duration");
        requireTotalDeadline(gitMaxDuration, gitHeaderTimeout, "git-max-duration", "git-header-timeout");
        requireTotalDeadline(gitMaxDuration, gitResponseIdleTimeout, "git-max-duration", "git-response-idle-timeout");
        requireTotalDeadline(sseMaxDuration, sseHeaderTimeout, "sse-max-duration", "sse-header-timeout");
        requireTotalDeadline(sseMaxDuration, sseResponseIdleTimeout, "sse-max-duration", "sse-response-idle-timeout");
        ssePath = ssePath == null ? "" : ssePath.trim();
        if (sseEnabled && ssePath.isEmpty()) {
            throw new IllegalArgumentException(
                    "gateway.assessment-transport.sse-path is required when sse-enabled is true");
        }
        if (sseEnabled && !isPrivateSsePath(ssePath)) {
            throw new IllegalArgumentException(
                    "gateway.assessment-transport.sse-path must be a private assessment path disjoint from Git");
        }
        if (!sseEnabled && !ssePath.isEmpty() && !isPrivateSsePath(ssePath)) {
            throw new IllegalArgumentException(
                    "gateway.assessment-transport.sse-path must be a private assessment path disjoint from Git");
        }
    }

    private static void requireTotalDeadline(Duration total, Duration phase, String property, String phaseProperty) {
        if (total.compareTo(phase) < 0) {
            throw new IllegalArgumentException("gateway.assessment-transport." + property
                    + " must be at least " + phaseProperty);
        }
    }

    private static void requireConnectTimeoutBounded(Duration timeout, String property) {
        if (timeout.compareTo(Duration.ofMillis(MAX_CONNECT_TIMEOUT_MILLIS)) > 0) {
            throw new IllegalArgumentException("gateway.assessment-transport." + property
                    + " must not exceed " + MAX_CONNECT_TIMEOUT_MILLIS + "ms");
        }
    }

    private static boolean isPrivateSsePath(String path) {
        if (!path.startsWith(PRIVATE_ASSESSMENT_PREFIX) || path.contains("..") || path.contains("?")) {
            return false;
        }
        String relativePath = path.substring(PRIVATE_ASSESSMENT_PREFIX.length());
        int nextSlash = relativePath.indexOf('/');
        String firstSegment = nextSlash < 0 ? relativePath : relativePath.substring(0, nextSlash);
        return !firstSegment.isBlank() && !"**".equals(firstSegment) && !PATH_MATCHER.match(firstSegment, "git");
    }

    private static void requirePositive(Duration value, String property) {
        if (value == null || value.isZero() || value.isNegative()) {
            throw new IllegalArgumentException("gateway.assessment-transport." + property + " must be positive");
        }
    }
}
