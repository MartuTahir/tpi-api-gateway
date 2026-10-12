package ar.edu.utn.frc.tup.p4.apigateway.repository;

import ar.edu.utn.frc.tup.p4.apigateway.repository.SessionRepository.SessionState;
import ar.edu.utn.frc.tup.p4.apigateway.repository.impl.RedisSessionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.ReactiveValueOperations;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The lookup order of the session key: {@code session:{userId}:{sid}} first,
 * then the legacy {@code session:{userId}} kept for tokens issued before the
 * per-session layout. Unit-level: the Redis client is a mock, what is tested is
 * which answer each combination of keys produces.
 */
@SuppressWarnings("unchecked")
class RedisSessionRepositoryTest {

    private static final String USER = "u-1";
    private static final String SID = "sid-1";

    private final ReactiveValueOperations<String, String> values = mock(ReactiveValueOperations.class);
    private final ReactiveStringRedisTemplate redis = mock(ReactiveStringRedisTemplate.class);
    private final RedisSessionRepository repository = new RedisSessionRepository(redis, true);

    @BeforeEach
    void wire() {
        when(redis.opsForValue()).thenReturn(values);
        when(values.get("session:" + USER + ":" + SID)).thenReturn(Mono.empty());
        when(values.get("session:" + USER)).thenReturn(Mono.empty());
    }

    @Test
    void the_per_session_key_makes_the_session_Active() {
        when(values.get("session:" + USER + ":" + SID)).thenReturn(Mono.just("{\"sid\":\"sid-1\"}"));

        StepVerifier.create(repository.findSession(USER, SID))
                .assertNext(state -> assertThat(state).isEqualTo(new SessionState.Active(SID)))
                .verifyComplete();
    }

    @Test
    void a_legacy_key_with_the_SAME_sid_is_Active() {
        when(values.get("session:" + USER)).thenReturn(Mono.just(SID));

        StepVerifier.create(repository.findSession(USER, SID))
                .assertNext(state -> assertThat(state).isEqualTo(new SessionState.Active(SID)))
                .verifyComplete();
    }

    @Test
    void disabled_fallback_rejects_legacy_session_without_a_second_read() {
        when(values.get("session:" + USER)).thenReturn(Mono.just(SID));
        RedisSessionRepository currentOnly = new RedisSessionRepository(redis, false);
        StepVerifier.create(currentOnly.findSession(USER, SID))
                .assertNext(state -> assertThat(state).isInstanceOf(SessionState.Absent.class))
                .verifyComplete();
        verify(values, never()).get("session:" + USER);
    }

    @Test
    void an_active_current_session_does_not_read_the_legacy_key() {
        when(values.get("session:" + USER + ":" + SID)).thenReturn(Mono.just("active"));
        StepVerifier.create(repository.findSession(USER, SID)).expectNext(new SessionState.Active(SID))
                .verifyComplete();
        verify(values, never()).get("session:" + USER);
    }

    @Test
    void a_legacy_key_with_a_DIFFERENT_sid_is_Absent() {
        // The legacy key holds the one session an old login left behind. A token
        // from any other session must not ride on it.
        when(values.get("session:" + USER)).thenReturn(Mono.just("another-sid"));

        StepVerifier.create(repository.findSession(USER, SID))
                .assertNext(state -> assertThat(state).isInstanceOf(SessionState.Absent.class))
                .verifyComplete();
    }

    @Test
    void no_key_at_all_is_Absent() {
        StepVerifier.create(repository.findSession(USER, SID))
                .assertNext(state -> assertThat(state).isInstanceOf(SessionState.Absent.class))
                .verifyComplete();
    }

    @Test
    void a_Redis_failure_is_Unavailable_and_NOT_Absent() {
        // Mixing the two would log out a valid session because Redis went down.
        RuntimeException boom = new IllegalStateException("redis down");
        when(values.get("session:" + USER + ":" + SID)).thenReturn(Mono.error(boom));

        StepVerifier.create(repository.findSession(USER, SID))
                .assertNext(state -> {
                    assertThat(state).isInstanceOf(SessionState.Unavailable.class);
                    assertThat(((SessionState.Unavailable) state).cause()).isSameAs(boom);
                })
                .verifyComplete();
    }
}
