package ar.edu.utn.frc.tup.p4.apigateway.repository.impl;

import ar.edu.utn.frc.tup.p4.apigateway.repository.AgentRepository;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.stereotype.Repository;
import reactor.core.publisher.Mono;

/** Performs one uncached, read-only Redis lookup for an agent token. */
@Repository
public class RedisAgentRepository implements AgentRepository {

    /** Prefix used by the Users service for agent liveness keys. */
    private static final String KEY_PREFIX = "agent:";

    /** Reactive Redis client shared with other gateway state checks. */
    private final ReactiveStringRedisTemplate redis;

    /**
     * Creates the Redis-backed agent repository.
     *
     * @param redisTemplate reactive Redis client
     */
    public RedisAgentRepository(ReactiveStringRedisTemplate redisTemplate) {
        this.redis = redisTemplate;
    }

    /**
     * Reads {@code agent:<pat_id>} once. Any returned value means active.
     *
     * @param patId canonical personal access token UUID
     * @return the current key state, never empty
     */
    @Override
    public Mono<AgentState> findToken(String patId) {
        return redis.opsForValue().get(KEY_PREFIX + patId)
                .<AgentState>map(ignored -> new AgentState.Present())
                .defaultIfEmpty(new AgentState.Absent())
                .onErrorResume(error -> Mono.just(new AgentState.Unavailable(error)));
    }
}
