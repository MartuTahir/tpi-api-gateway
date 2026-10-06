package ar.edu.utn.frc.tup.p4.apigateway.repository.impl;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.SessionCacheProperties;
import ar.edu.utn.frc.tup.p4.apigateway.repository.SessionRepository;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Repository;
import reactor.core.publisher.Mono;

/**
 * DEC-25 - in-process cache with a short TTL that absorbs Redis hiccups
 * (fail-closed fallback). {@link SessionState.Unavailable} is intentionally
 * NOT cached: caching a Redis failure would turn a hiccup into a guaranteed
 * outage for the cache window.
 */
// A deliberate departure from v5's text: it redefines "immediate
// invalidation" from 0s to <=3s. The risk it mitigates is NOT load (120
// concurrent users are ~1200 GET/s against a Redis doing ~100k ops/s) but
// AVAILABILITY: with DEC-01 fail-closed, a dead Redis was a dead platform.
// With this cache, a hiccup is absorbed and a dead Redis becomes a bounded
// degradation instead of a total outage.
@Repository
@Primary
public class CachingSessionRepository implements SessionRepository {

    /** Underlying session repository queried on cache miss. */
    private final SessionRepository delegate;
    /** Caffeine cache of resolved session states keyed by user id. */
    private final Cache<String, SessionState> cache;

    /**
     * Builds a Caffeine-backed cache in front of the given repository.
     * @param sessionRepository Redis-backed repository used on cache miss.
     * @param props             cache TTL and maximum size settings.
     */
    public CachingSessionRepository(
            @Qualifier("redisSessionRepository") SessionRepository sessionRepository,
            SessionCacheProperties props) {
        this.delegate = sessionRepository;
        this.cache = Caffeine.newBuilder()
                .expireAfterWrite(props.ttl())
                .maximumSize(props.maxSize())
                .build();
    }

    /**
     * Resolves the session state, hitting the cache first and falling back to
     * the delegate. Overrides MUST keep the {@code Unavailable} exclusion.
     * @param userId user identifier whose session is being resolved.
     * @return a {@link Mono} emitting the resolved session state.
     */
    @Override
    public Mono<SessionState> findSession(String userId, String sid) {
        String key = userId + ':' + sid;
        SessionState cached = cache.getIfPresent(key);
        if (cached != null) {
            return Mono.just(cached);
        }
        return delegate.findSession(userId, sid).doOnNext(status -> {
            // Unavailable NO: caching a Redis failure for 3s turns a hiccup
            // into a guaranteed 3s outage.
            if (!(status instanceof SessionState.Unavailable)) {
                cache.put(key, status);
            }
        });
    }
}
