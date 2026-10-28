package ar.edu.utn.frc.tup.p4.apigateway.config.properties;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Bounds the local cache of resolved organization states.
 *
 * @param ttl how long a resolved organization state remains cached
 * @param maxSize maximum number of organization states kept in memory
 */
@ConfigurationProperties(prefix = "gateway.organization-state-cache")
public record OrganizationStateCacheProperties(Duration ttl, long maxSize) {
}
