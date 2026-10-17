package ar.edu.utn.frc.tup.p4.apigateway.repository.impl;

import ar.edu.utn.frc.tup.p4.apigateway.repository.OrganizationStateRepository;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.stereotype.Repository;
import reactor.core.publisher.Mono;

import java.util.Locale;

/** Reads organization status values from the shared Redis key. */
@Repository
public class RedisOrganizationStateRepository implements OrganizationStateRepository {

    /** Prefix for live organization status values. */
    public static final String KEY_PREFIX = "organization:";
    /** Suffix for live organization status values. */
    public static final String KEY_SUFFIX = ":status";

    /** Reactive Redis client used for organization status reads. */
    private final ReactiveStringRedisTemplate redis;

    /**
     * Creates a read-only Redis repository.
     *
     * @param redisTemplate reactive string Redis client
     */
    public RedisOrganizationStateRepository(ReactiveStringRedisTemplate redisTemplate) {
        this.redis = redisTemplate;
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
        return redis.opsForValue().get(key(organizationId))
                .<OrganizationState>map(this::state)
                .defaultIfEmpty(new OrganizationState.Unavailable(
                        new IllegalStateException("Organization status is missing")))
                .onErrorResume(error -> Mono.just(new OrganizationState.Unavailable(error)));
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
