package ar.edu.utn.frc.tup.p4.apigateway.config.properties;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Short local cache for organization status read from Redis.
 *
 * @param ttl how long a resolved status remains valid
 * @param maxSize maximum number of organization statuses retained
 */
@ConfigurationProperties(prefix = "gateway.organization-state-cache")
public record OrganizationStateCacheProperties(Duration ttl, long maxSize) {
}
