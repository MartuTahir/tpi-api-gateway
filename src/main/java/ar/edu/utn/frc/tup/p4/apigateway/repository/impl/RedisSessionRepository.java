package ar.edu.utn.frc.tup.p4.apigateway.repository.impl;

import ar.edu.utn.frc.tup.p4.apigateway.repository.SessionRepository;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.stereotype.Repository;
import reactor.core.publisher.Mono;

/**
 * Reads session identifiers from Redis without modifying session state.
 * Distinguishes active and absent sessions from Redis failures so callers can
 * enforce fail-closed behavior.
 */
// The only read the gateway does against Redis: it never writes, never
// deletes. The `session:{userId}` key is written by users-service's login and
// deleted by its logout and its deactivation (DEC-22). Key present -> ACTIVE,
// key absent -> ABSENT, Redis error -> UNAVAILABLE (DEC-01, fail closed).
// Confusing an error with an absent key is fail open disguised as fail
// closed: a valid session would be logged out just because Redis went down.
@Repository
public class RedisSessionRepository implements SessionRepository {

    /** Reactive Redis client used for session lookups. */
    private final ReactiveStringRedisTemplate redis;

    /**
     * Creates a Redis-backed session repository.
     *
     * @param redisTemplate reactive Redis client
     */
    public RedisSessionRepository(ReactiveStringRedisTemplate redisTemplate) {
        this.redis = redisTemplate;
    }

    /**
     * Finds the session identifier associated with a user.
     * Overrides must preserve the distinction between an absent key and a
     * Redis failure to maintain fail-closed behavior.
     *
     * @param userId user whose session is requested
     * @return publisher containing the current session state
     */
    @Override
    public Mono<SessionState> findSid(String userId) {
        return redis.opsForValue().get("session:" + userId)
                .<SessionState>map(SessionState.Active::new)
                .defaultIfEmpty(new SessionState.Absent())
                .onErrorResume(e -> Mono.just(new SessionState.Unavailable(e)));
    }
}
