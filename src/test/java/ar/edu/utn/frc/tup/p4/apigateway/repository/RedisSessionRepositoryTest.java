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

/** Verifies that only the current per-session Redis key is accepted. */
@SuppressWarnings("unchecked")
class RedisSessionRepositoryTest {

    private static final String USER = "u-1";
    private static final String SID = "sid-1";

    private final ReactiveValueOperations<String, String> values = mock(ReactiveValueOperations.class);
    private final ReactiveStringRedisTemplate redis = mock(ReactiveStringRedisTemplate.class);
    private final RedisSessionRepository repository = new RedisSessionRepository(redis);

    @BeforeEach
    void wire() {
        when(redis.opsForValue()).thenReturn(values);
        when(values.get("session:" + USER + ":" + SID)).thenReturn(Mono.empty());
    }

    @Test
    void the_per_session_key_makes_the_session_Active() {
        when(values.get("session:" + USER + ":" + SID)).thenReturn(Mono.just("{\"sid\":\"sid-1\"}"));

        StepVerifier.create(repository.findSession(USER, SID))
                .assertNext(state -> assertThat(state).isEqualTo(new SessionState.Active(SID)))
                .verifyComplete();
    }

    @Test
    void a_user_only_legacy_key_is_ignored() {
        when(values.get("session:" + USER)).thenReturn(Mono.just(SID));

        StepVerifier.create(repository.findSession(USER, SID))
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
    void a_different_per_session_key_is_Absent() {
        when(values.get("session:" + USER + ":another-sid")).thenReturn(Mono.just("active"));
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
