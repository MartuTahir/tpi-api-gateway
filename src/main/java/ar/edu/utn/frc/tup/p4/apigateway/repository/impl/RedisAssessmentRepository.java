package ar.edu.utn.frc.tup.p4.apigateway.repository.impl;

import ar.edu.utn.frc.tup.p4.apigateway.repository.AssessmentRepository;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.stereotype.Repository;
import reactor.core.publisher.Mono;

/** Performs one uncached, read-only Redis lookup for an assessment attempt. */
@Repository
public class RedisAssessmentRepository implements AssessmentRepository {

    /** Prefix used by the Users service for assessment liveness keys. */
    private static final String KEY_PREFIX = "assessment:";

    /** Reactive Redis client shared with other gateway state checks. */
    private final ReactiveStringRedisTemplate redis;

    /**
     * Creates the Redis-backed assessment repository.
     *
     * @param redisTemplate reactive Redis client
     */
    public RedisAssessmentRepository(ReactiveStringRedisTemplate redisTemplate) {
        this.redis = redisTemplate;
    }

    /**
     * Reads {@code assessment:<aid>} once. Any returned value means active.
     *
     * @param attemptId canonical attempt UUID
     * @return the current key state, never empty
     */
    @Override
    public Mono<AssessmentState> findAttempt(String attemptId) {
        return redis.opsForValue().get(KEY_PREFIX + attemptId)
                .<AssessmentState>map(ignored -> new AssessmentState.Present())
                .defaultIfEmpty(new AssessmentState.Absent())
                .onErrorResume(error -> Mono.just(new AssessmentState.Unavailable(error)));
    }
}
