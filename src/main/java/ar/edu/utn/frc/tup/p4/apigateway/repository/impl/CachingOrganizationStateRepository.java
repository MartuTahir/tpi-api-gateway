package ar.edu.utn.frc.tup.p4.apigateway.repository.impl;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.OrganizationStateCacheProperties;
import ar.edu.utn.frc.tup.p4.apigateway.repository.OrganizationStateRepository;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Repository;
import reactor.core.publisher.Mono;

/** Caches resolved organization status briefly; Redis failures are never cached. */
@Repository
@Primary
public class CachingOrganizationStateRepository implements OrganizationStateRepository {

    /** Redis-backed source of status values on cache misses. */
    private final OrganizationStateRepository delegate;
    /** Cache of resolved statuses, keyed by organization id. */
    private final Cache<String, OrganizationState> cache;

    /**
     * Creates a short-lived cache in front of the Redis repository.
     *
     * @param redisRepository Redis-backed organization status reader
     * @param properties TTL and cache-size settings
     */
    public CachingOrganizationStateRepository(
            @Qualifier("redisOrganizationStateRepository") OrganizationStateRepository redisRepository,
            OrganizationStateCacheProperties properties) {
        this.delegate = redisRepository;
        this.cache = Caffeine.newBuilder()
                .expireAfterWrite(properties.ttl())
                .maximumSize(properties.maxSize())
                .build();
    }

    /**
     * Resolves one organization's status, caching only active and suspended values.
     *
     * @param organizationId organization UUID
     * @return the resolved organization state
     */
    @Override
    public Mono<OrganizationState> findOrganizationState(String organizationId) {
        OrganizationState cached = cache.getIfPresent(organizationId);
        if (cached != null) {
            return Mono.just(cached);
        }
        return delegate.findOrganizationState(organizationId).doOnNext(state -> {
            if (!(state instanceof OrganizationState.Unavailable)) {
                cache.put(organizationId, state);
            }
        });
    }
}
