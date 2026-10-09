package ar.edu.utn.frc.tup.p4.apigateway.repository.impl;

import ar.edu.utn.frc.tup.p4.apigateway.repository.SessionRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.stereotype.Repository;
import reactor.core.publisher.Mono;

/**
 * Reads session identifiers from Redis without modifying session state.
 * Distinguishes active and absent sessions from Redis failures so callers can
 * enforce fail-closed behavior.
 */
// This repository only reads session keys: it never writes or deletes. The
// `session:{userId}:{sid}` key is written by users-service's login
// and deleted by logout, remote close or deactivation. Key present -> ACTIVE,
// key absent -> ABSENT, Redis error -> UNAVAILABLE (DEC-01, fail closed).
// Confusing an error with an absent key is fail open disguised as fail
// closed: a valid session would be logged out just because Redis went down.
@Repository
public class RedisSessionRepository implements SessionRepository {

    /** Reactive Redis client used for session lookups. */
    private final ReactiveStringRedisTemplate redis;

    /** Migration switch for tokens minted before users 2.1.0. */
    private final boolean legacyFallbackEnabled;

    /**
     * Creates a Redis-backed session repository.
     *
     * @param redisTemplate reactive Redis client
     */
    public RedisSessionRepository(ReactiveStringRedisTemplate redisTemplate) {
        this(redisTemplate, true);
    }

    /**
     * Creates a repository with the configured migration switch.
     * @param redisTemplate reactive Redis client
     * @param legacyEnabled whether pre-2.1.0 sessions may use the legacy key
     */
    @Autowired
    public RedisSessionRepository(ReactiveStringRedisTemplate redisTemplate,
            @Value("${gateway.session.legacy-fallback.enabled:true}") boolean legacyEnabled) {
        this.redis = redisTemplate;
        this.legacyFallbackEnabled = legacyEnabled;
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
    public Mono<SessionState> findSession(String userId, String sid) {
        return redis.opsForValue().get("session:" + userId + ":" + sid)
                .<SessionState>map(ignored -> new SessionState.Active(sid))
                // Only sessions minted before users 2.1.0 need this fallback, bounded by
                // their access-token lifetime. Disable/remove it one access-token TTL after
                // users 2.1.0 is deployed. Users deletes matching legacy keys on closure.
                .switchIfEmpty(Mono.defer(() -> legacyFallbackEnabled
                        ? redis.opsForValue().get("session:" + userId)
                                .filter(sid::equals).<SessionState>map(SessionState.Active::new)
                        : Mono.empty()))
                .defaultIfEmpty(new SessionState.Absent())
                .onErrorResume(e -> Mono.just(new SessionState.Unavailable(e)));
    }
}
