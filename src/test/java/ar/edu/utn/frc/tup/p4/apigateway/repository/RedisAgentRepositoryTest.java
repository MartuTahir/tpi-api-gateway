package ar.edu.utn.frc.tup.p4.apigateway.repository;

import ar.edu.utn.frc.tup.p4.apigateway.repository.AgentRepository.AgentState;
import ar.edu.utn.frc.tup.p4.apigateway.repository.impl.RedisAgentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.ReactiveValueOperations;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SuppressWarnings("unchecked")
class RedisAgentRepositoryTest {

    private static final String PAT_ID = "a3f1c2e4-77c1-4bd9-a11a-f1aaf1b2c3d4";
    private static final String KEY = "agent:" + PAT_ID;

    private final ReactiveValueOperations<String, String> values = mock(ReactiveValueOperations.class);
    private final ReactiveStringRedisTemplate redis = mock(ReactiveStringRedisTemplate.class);
    private final RedisAgentRepository repository = new RedisAgentRepository(redis);

    @BeforeEach
    void wire() {
        when(redis.opsForValue()).thenReturn(values);
        when(values.get(KEY)).thenReturn(Mono.empty());
    }

    @Test
    void reads_the_exact_agent_key_and_treats_any_present_value_as_active() {
        when(values.get(KEY)).thenReturn(Mono.just("1781000000"));

        StepVerifier.create(repository.findToken(PAT_ID))
                .assertNext(state -> assertThat(state).isEqualTo(new AgentState.Present()))
                .verifyComplete();

        verify(values).get(KEY);
    }

    @Test
    void absent_and_redis_failure_are_distinct() {
        StepVerifier.create(repository.findToken(PAT_ID))
                .assertNext(state -> assertThat(state).isInstanceOf(AgentState.Absent.class))
                .verifyComplete();

        RuntimeException failure = new IllegalStateException("redis down");
        when(values.get(KEY)).thenReturn(Mono.error(failure));
        StepVerifier.create(repository.findToken(PAT_ID))
                .assertNext(state -> {
                    assertThat(state).isInstanceOf(AgentState.Unavailable.class);
                    assertThat(((AgentState.Unavailable) state).cause()).isSameAs(failure);
                })
                .verifyComplete();
    }
}
