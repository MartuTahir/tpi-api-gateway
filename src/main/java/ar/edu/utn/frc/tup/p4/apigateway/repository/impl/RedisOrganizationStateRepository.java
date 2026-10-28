package ar.edu.utn.frc.tup.p4.apigateway.repository.impl;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.OrganizationStateCacheProperties;
import ar.edu.utn.frc.tup.p4.apigateway.repository.OrganizationStateRepository;
import ar.edu.utn.frc.tup.p4.apigateway.repository.OrganizationStateRepository.OrganizationState;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Ticker;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.stereotype.Repository;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.Locale;

/** Reads and briefly caches resolved organization status values from Redis. */
@Repository
public class RedisOrganizationStateRepository implements OrganizationStateRepository {

    /** Prefix for live organization status values. */
    public static final String KEY_PREFIX = "organization:";
    /** Suffix for live organization status values. */
    public static final String KEY_SUFFIX = ":status";

    /** Reactive Redis client used for organization status reads. */
    private final ReactiveStringRedisTemplate redis;
    /** Caffeine cache of resolved states, keyed by organization id. */
    private final Cache<String, OrganizationState> cache;

    /**
     * Creates a read-only Redis repository with a bounded local cache.
     *
     * @param redisTemplate reactive string Redis client
     * @param cacheProperties cache TTL and maximum size
     */
    @Autowired
    public RedisOrganizationStateRepository(ReactiveStringRedisTemplate redisTemplate,
                                            OrganizationStateCacheProperties cacheProperties) {
        this(redisTemplate, cacheProperties, Ticker.systemTicker());
    }

    RedisOrganizationStateRepository(ReactiveStringRedisTemplate redisTemplate,
                                     OrganizationStateCacheProperties cacheProperties,
                                     Ticker ticker) {
        this.redis = redisTemplate;
        Duration ttl = cacheProperties.ttl();
        this.cache = Caffeine.newBuilder()
                .expireAfterWrite(ttl)
                .maximumSize(cacheProperties.maxSize())
                .ticker(ticker)
                .build();
    }

    /**
     * Reads {@code organization:{id}:status}. A missing or unrecognized value
     * is unavailable: a caller cannot safely infer that the organization is active.
     *
     * @param organizationId validated organization UUID
     * @return the resolved state or an unavailable result
     */
    @Override
    public Mono<OrganizationState> findOrganizationState(String organizationId) {
        OrganizationState cached = cache.getIfPresent(organizationId);
        if (cached != null) {
            return Mono.just(cached);
        }
        return redis.opsForValue().get(key(organizationId))
                .<OrganizationState>map(this::state)
                .defaultIfEmpty(new OrganizationState.Unavailable(
                        new IllegalStateException("Organization status is missing")))
                .onErrorResume(error -> Mono.just(new OrganizationState.Unavailable(error)))
                .doOnNext(state -> {
                    if (!(state instanceof OrganizationState.Unavailable)) {
                        cache.put(organizationId, state);
                    }
                });
    }

    /**
     * Builds the shared Redis key.
     *
     * @param organizationId organization UUID
     * @return Redis key for the organization's live status
     */
    public static String key(String organizationId) {
        return KEY_PREFIX + organizationId + KEY_SUFFIX;
    }

    private OrganizationState state(String value) {
        return switch (value.trim().toUpperCase(Locale.ROOT)) {
            case "ACTIVE" -> new OrganizationState.Active();
            case "SUSPENDED" -> new OrganizationState.Suspended();
            default -> new OrganizationState.Unavailable(
                    new IllegalStateException("Organization status is unrecognized"));
        };
    }
}
