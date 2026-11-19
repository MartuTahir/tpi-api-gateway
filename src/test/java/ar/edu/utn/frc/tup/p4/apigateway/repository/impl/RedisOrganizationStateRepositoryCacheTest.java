package ar.edu.utn.frc.tup.p4.apigateway.repository.impl;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.OrganizationStateCacheProperties;
import ar.edu.utn.frc.tup.p4.apigateway.repository.OrganizationStateRepository.OrganizationState;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.ReactiveValueOperations;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Verifies the bounded repository cache honors its TTL and refreshes Redis afterward. */
@SuppressWarnings("unchecked")
class RedisOrganizationStateRepositoryCacheTest {

    private static final String ORGANIZATION_ID = "org-cache-test";
    private static final String REDIS_KEY = "organization:org-cache-test:status";

    @Test
    void a_cached_status_expires_at_the_configured_ttl() {
        ReactiveValueOperations<String, String> values = mock(ReactiveValueOperations.class);
        ReactiveStringRedisTemplate redis = mock(ReactiveStringRedisTemplate.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.get(REDIS_KEY)).thenReturn(Mono.just("ACTIVE"), Mono.just("SUSPENDED"));

        AtomicLong nanos = new AtomicLong();
        RedisOrganizationStateRepository repository = new RedisOrganizationStateRepository(redis,
                new OrganizationStateCacheProperties(Duration.ofNanos(10), 10), nanos::get);

        StepVerifier.create(repository.findOrganizationState(ORGANIZATION_ID))
                .expectNext(new OrganizationState.Active()).verifyComplete();
        StepVerifier.create(repository.findOrganizationState(ORGANIZATION_ID))
                .expectNext(new OrganizationState.Active()).verifyComplete();

        nanos.set(Duration.ofNanos(11).toNanos());
        StepVerifier.create(repository.findOrganizationState(ORGANIZATION_ID))
                .expectNext(new OrganizationState.Suspended()).verifyComplete();

        verify(values, times(2)).get(REDIS_KEY);
    }
}
