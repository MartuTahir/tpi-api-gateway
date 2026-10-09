package ar.edu.utn.frc.tup.p4.apigateway.repository;

import ar.edu.utn.frc.tup.p4.apigateway.repository.AssessmentRepository.AssessmentState;
import ar.edu.utn.frc.tup.p4.apigateway.repository.impl.RedisAssessmentRepository;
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

@SuppressWarnings("unchecked")
class RedisAssessmentRepositoryTest {

    private static final String ATTEMPT_ID = "a3f1c2e4-77c1-4bd9-a11a-f1aaf1b2c3d4";
    private static final String KEY = "assessment:" + ATTEMPT_ID;

    private final ReactiveValueOperations<String, String> values = mock(ReactiveValueOperations.class);
    private final ReactiveStringRedisTemplate redis = mock(ReactiveStringRedisTemplate.class);
    private final RedisAssessmentRepository repository = new RedisAssessmentRepository(redis);

    @BeforeEach
    void wire() {
        when(redis.opsForValue()).thenReturn(values);
        when(values.get(KEY)).thenReturn(Mono.empty());
    }

    @Test
    void reads_the_exact_assessment_key_and_treats_any_present_value_as_active() {
        when(values.get(KEY)).thenReturn(Mono.just("not-interpreted"));

        StepVerifier.create(repository.findAttempt(ATTEMPT_ID))
                .assertNext(state -> assertThat(state).isEqualTo(new AssessmentState.Present()))
                .verifyComplete();

        verify(values).get(KEY);
    }

    @Test
    void absent_and_redis_failure_are_distinct() {
        StepVerifier.create(repository.findAttempt(ATTEMPT_ID))
                .assertNext(state -> assertThat(state).isInstanceOf(AssessmentState.Absent.class))
                .verifyComplete();

        RuntimeException failure = new IllegalStateException("redis down");
        when(values.get(KEY)).thenReturn(Mono.error(failure));
        StepVerifier.create(repository.findAttempt(ATTEMPT_ID))
                .assertNext(state -> {
                    assertThat(state).isInstanceOf(AssessmentState.Unavailable.class);
                    assertThat(((AssessmentState.Unavailable) state).cause()).isSameAs(failure);
                })
                .verifyComplete();
    }

    @Test
    void the_repository_uses_get_only() {
        repository.findAttempt(ATTEMPT_ID).block();

        verify(redis, never()).delete(KEY);
        verify(values, never()).set(KEY, "value");
    }
}
