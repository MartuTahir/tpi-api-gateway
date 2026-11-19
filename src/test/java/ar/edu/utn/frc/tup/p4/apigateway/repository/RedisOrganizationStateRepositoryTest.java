package ar.edu.utn.frc.tup.p4.apigateway.repository;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.OrganizationStateCacheProperties;
import ar.edu.utn.frc.tup.p4.apigateway.repository.OrganizationStateRepository.OrganizationState;
import ar.edu.utn.frc.tup.p4.apigateway.repository.impl.RedisOrganizationStateRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.ReactiveValueOperations;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Verifies the Users-to-gateway organization status key and value contract. */
@SuppressWarnings("unchecked")
class RedisOrganizationStateRepositoryTest {

    private static final String ORGANIZATION_ID = "org-1";

    private final ReactiveValueOperations<String, String> values = mock(ReactiveValueOperations.class);
    private final ReactiveStringRedisTemplate redis = mock(ReactiveStringRedisTemplate.class);
    private final RedisOrganizationStateRepository repository = new RedisOrganizationStateRepository(
            redis, new OrganizationStateCacheProperties(Duration.ofSeconds(3), 10_000));

    @BeforeEach
    void wire() {
        when(redis.opsForValue()).thenReturn(values);
    }

    @Test
    void reads_the_active_status_from_the_shared_key() {
        when(values.get("organization:org-1:status")).thenReturn(Mono.just("ACTIVE"));

        StepVerifier.create(repository.findOrganizationState(ORGANIZATION_ID))
                .expectNext(new OrganizationState.Active()).verifyComplete();
    }

    @Test
    void reads_the_suspended_status_from_the_shared_key() {
        when(values.get("organization:org-1:status")).thenReturn(Mono.just("SUSPENDED"));

        StepVerifier.create(repository.findOrganizationState(ORGANIZATION_ID))
                .expectNext(new OrganizationState.Suspended()).verifyComplete();
    }

    @Test
    void reuses_a_resolved_status_during_the_cache_window() {
        when(values.get("organization:org-1:status"))
                .thenReturn(Mono.just("ACTIVE"), Mono.just("SUSPENDED"));

        StepVerifier.create(repository.findOrganizationState(ORGANIZATION_ID))
                .expectNext(new OrganizationState.Active()).verifyComplete();
        StepVerifier.create(repository.findOrganizationState(ORGANIZATION_ID))
                .expectNext(new OrganizationState.Active()).verifyComplete();
    }

    @Test
    void a_missing_status_is_unavailable_not_active() {
        when(values.get("organization:org-1:status")).thenReturn(Mono.empty());

        StepVerifier.create(repository.findOrganizationState(ORGANIZATION_ID))
                .assertNext(state -> assertThat(state).isInstanceOfSatisfying(OrganizationState.Unavailable.class,
                        unavailable -> assertThat(unavailable.cause())
                                .isInstanceOf(OrganizationStateRepository.StatusMissingException.class)))
                .verifyComplete();
    }

    @Test
    void unknown_values_and_redis_errors_are_unavailable() {
        when(values.get("organization:org-1:status"))
                .thenReturn(Mono.just("UNKNOWN"), Mono.error(new IllegalStateException("redis down")));

        StepVerifier.create(repository.findOrganizationState(ORGANIZATION_ID))
                .assertNext(state -> assertThat(state).isInstanceOfSatisfying(OrganizationState.Unavailable.class,
                        unavailable -> assertThat(unavailable.cause())
                                .isNotInstanceOf(OrganizationStateRepository.StatusMissingException.class)))
                .verifyComplete();
        StepVerifier.create(repository.findOrganizationState(ORGANIZATION_ID))
                .assertNext(state -> assertThat(state).isInstanceOfSatisfying(OrganizationState.Unavailable.class,
                        unavailable -> assertThat(unavailable.cause())
                                .isNotInstanceOf(OrganizationStateRepository.StatusMissingException.class)))
                .verifyComplete();
    }
}
