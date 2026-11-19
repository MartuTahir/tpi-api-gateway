package ar.edu.utn.frc.tup.p4.apigateway.config.properties;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * DEC-25: local cache of {@code session:{userId}:{sid}}. Short TTL on purpose.
 *
 * @param ttl how long a cached session entry stays valid
 * @param maxSize maximum number of session entries kept in memory
 */
@ConfigurationProperties(prefix = "gateway.session-cache")
public record SessionCacheProperties(Duration ttl, long maxSize) {
}
