package ar.edu.utn.frc.tup.p4.apigateway.repository;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.OrganizationStateCacheProperties;
import ar.edu.utn.frc.tup.p4.apigateway.repository.OrganizationStateRepository.OrganizationState;
import ar.edu.utn.frc.tup.p4.apigateway.repository.impl.CachingOrganizationStateRepository;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/** Pins the short organization-state cache and its fail-closed cache policy. */
class CachingOrganizationStateRepositoryTest {

    private final OrganizationStateCacheProperties properties =
            new OrganizationStateCacheProperties(Duration.ofSeconds(3), 100);

    @Test
    void consecutive_status_reads_share_one_redis_result() {
        AtomicInteger reads = new AtomicInteger();
        var cache = new CachingOrganizationStateRepository(id -> {
            reads.incrementAndGet();
            return Mono.just(new OrganizationState.Active());
        }, properties);

        StepVerifier.create(cache.findOrganizationState("org-1"))
                .expectNext(new OrganizationState.Active()).verifyComplete();
        StepVerifier.create(cache.findOrganizationState("org-1"))
                .expectNext(new OrganizationState.Active()).verifyComplete();

        assertThat(reads.get()).isEqualTo(1);
    }

    @Test
    void unavailable_status_is_not_cached() {
        AtomicInteger reads = new AtomicInteger();
        var cache = new CachingOrganizationStateRepository(id -> {
            reads.incrementAndGet();
            return Mono.just(new OrganizationState.Unavailable(new IllegalStateException("missing")));
        }, properties);

        StepVerifier.create(cache.findOrganizationState("org-1")).expectNextCount(1).verifyComplete();
        StepVerifier.create(cache.findOrganizationState("org-1")).expectNextCount(1).verifyComplete();

        assertThat(reads.get()).isEqualTo(2);
    }

    @Test
    void active_and_suspended_states_expire_after_the_configured_ttl() throws InterruptedException {
        AtomicInteger reads = new AtomicInteger();
        var cache = new CachingOrganizationStateRepository(id -> {
            reads.incrementAndGet();
            return Mono.just(new OrganizationState.Active());
        }, new OrganizationStateCacheProperties(Duration.ofMillis(20), 100));

        StepVerifier.create(cache.findOrganizationState("org-1")).expectNextCount(1).verifyComplete();
        Thread.sleep(40);
        StepVerifier.create(cache.findOrganizationState("org-1")).expectNextCount(1).verifyComplete();

        assertThat(reads.get()).isEqualTo(2);
    }
}
