package ar.edu.utn.frc.tup.p4.apigateway.config.properties;

import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

/**
 * DEC-42 - maximum concurrency PER DESTINATION. The bulkhead measures
 * occupancy, the breaker measures failures: both are needed.
 *
 * @param enabled turning it off lets everything through
 * @param maxConcurrentCalls in-flight requests per destination serviceId
 * @param maxWait how long a request waits for a permit before rejection
 */
@Validated
@ConfigurationProperties(prefix = "gateway.bulkhead")
public record BulkheadProperties(boolean enabled,
                                 @Positive int maxConcurrentCalls,
                                 Duration maxWait) {
}
