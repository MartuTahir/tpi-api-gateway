package ar.edu.utn.frc.tup.p4.apigateway.config.properties;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/**
 * Limits and deadlines of the teacher local-Git transport. They are
 * independent from the student assessment lanes and are registered with
 * defaults through {@code @ConfigurationPropertiesScan}.
 *
 * @param gitMaxConcurrent maximum concurrent teacher Git transfers
 * @param gitHeaderTimeout upstream response-header deadline for Git
 * @param gitResponseIdleTimeout maximum quiet interval while writing a Git response
 * @param gitMaxDuration total admission-to-completion deadline for Git
 * @param connectTimeout connection establishment deadline for both profiles
 * @param maxRequestBytes maximum Git request body, including chunked uploads
 * @param exchangeTimeout total and response-header deadline for the small exchange
 * @param exchangeMaxRequestBytes maximum exchange request body
 * @param overloadRetryAfter retry delay advertised when the Git lane is full
 * @param unavailableRetryAfter retry delay advertised when the upstream cannot be reached
 */
@SuppressWarnings("PMD.CommentSize")
@ConfigurationProperties(prefix = "gateway.teacher-git-transport")
public record TeacherGitTransportProperties(
        @DefaultValue("50") int gitMaxConcurrent,
        @DefaultValue("300s") Duration gitHeaderTimeout,
        @DefaultValue("300s") Duration gitResponseIdleTimeout,
        @DefaultValue("30m") Duration gitMaxDuration,
        @DefaultValue("5s") Duration connectTimeout,
        @DefaultValue("52428800") long maxRequestBytes,
        @DefaultValue("30s") Duration exchangeTimeout,
        @DefaultValue("1048576") long exchangeMaxRequestBytes,
        @DefaultValue("5s") Duration overloadRetryAfter,
        @DefaultValue("10s") Duration unavailableRetryAfter) {

    /** Smallest Git response-header deadline compatible with the backend 120 s deadline. */
    private static final Duration MIN_GIT_HEADER_TIMEOUT = Duration.ofSeconds(120);

    /** Largest timeout representable by Spring Cloud Gateway's integer metadata. */
    private static final long MAX_CONNECT_TIMEOUT_MILLIS = Integer.MAX_VALUE;

    /** Validates the transport settings at startup. */
    public TeacherGitTransportProperties {
        if (gitMaxConcurrent <= 0) {
            throw new IllegalArgumentException("gateway.teacher-git-transport.git-max-concurrent must be positive");
        }
        requirePositive(gitHeaderTimeout, "git-header-timeout");
        if (gitHeaderTimeout.compareTo(MIN_GIT_HEADER_TIMEOUT) < 0) {
            throw new IllegalArgumentException(
                    "gateway.teacher-git-transport.git-header-timeout must be at least 120s");
        }
        requirePositive(gitResponseIdleTimeout, "git-response-idle-timeout");
        requirePositive(gitMaxDuration, "git-max-duration");
        requirePositive(connectTimeout, "connect-timeout");
        if (connectTimeout.toMillis() > MAX_CONNECT_TIMEOUT_MILLIS) {
            throw new IllegalArgumentException("gateway.teacher-git-transport.connect-timeout is too large");
        }
        requirePositive(maxRequestBytes, "max-request-bytes");
        requirePositive(exchangeTimeout, "exchange-timeout");
        requirePositive(exchangeMaxRequestBytes, "exchange-max-request-bytes");
        requirePositive(overloadRetryAfter, "overload-retry-after");
        requirePositive(unavailableRetryAfter, "unavailable-retry-after");
        requireTotalDeadline(gitMaxDuration, gitHeaderTimeout, "git-max-duration", "git-header-timeout");
        requireTotalDeadline(gitMaxDuration, gitResponseIdleTimeout, "git-max-duration", "git-response-idle-timeout");
    }

    private static void requireTotalDeadline(Duration total, Duration phase, String property, String phaseProperty) {
        if (total.compareTo(phase) < 0) {
            throw new IllegalArgumentException("gateway.teacher-git-transport." + property
                    + " must be at least " + phaseProperty);
        }
    }

    private static void requirePositive(long value, String property) {
        if (value <= 0) {
            throw new IllegalArgumentException("gateway.teacher-git-transport." + property + " must be positive");
        }
    }

    private static void requirePositive(Duration value, String property) {
        if (value == null || value.compareTo(Duration.ofMillis(1)) < 0) {
            throw new IllegalArgumentException("gateway.teacher-git-transport." + property + " must be at least 1ms");
        }
    }
}
