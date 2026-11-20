package ar.edu.utn.frc.tup.p4.apigateway.security;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.AgentProperties;
import ar.edu.utn.frc.tup.p4.apigateway.repository.AgentRepository;
import ar.edu.utn.frc.tup.p4.apigateway.repository.AgentRepository.AgentState;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class AgentValidatorTest {

    private static final String PAT_ID = "a3f1c2e4-77c1-4bd9-a11a-f1aaf1b2c3d4";

    private AgentValidator validator(AgentRepository repository) {
        return new AgentValidator(repository,
                new AgentProperties(Duration.ofSeconds(2), Duration.ofSeconds(5), List.of()));
    }

    @Test
    void present_key_is_active_and_absent_key_is_revoked() {
        StepVerifier.create(validator(id -> Mono.just(new AgentState.Present())).verify(PAT_ID))
                .expectNext(AgentValidator.Decision.ACTIVE).verifyComplete();
        StepVerifier.create(validator(id -> Mono.just(new AgentState.Absent())).verify(PAT_ID))
                .expectNext(AgentValidator.Decision.REVOKED).verifyComplete();
    }

    @Test
    void redis_errors_empty_results_and_read_timeouts_are_unverifiable() {
        StepVerifier.create(validator(id -> Mono.just(new AgentState.Unavailable(new IllegalStateException()))).verify(PAT_ID))
                .expectNext(AgentValidator.Decision.UNVERIFIABLE).verifyComplete();
        StepVerifier.create(validator(id -> Mono.error(new IllegalStateException())).verify(PAT_ID))
                .expectNext(AgentValidator.Decision.UNVERIFIABLE).verifyComplete();
        StepVerifier.create(validator(id -> Mono.empty()).verify(PAT_ID))
                .expectNext(AgentValidator.Decision.UNVERIFIABLE).verifyComplete();
        StepVerifier.withVirtualTime(() -> validator(id -> Mono.never()).verify(PAT_ID))
                .thenAwait(Duration.ofSeconds(2))
                .expectNext(AgentValidator.Decision.UNVERIFIABLE).verifyComplete();
    }

    @Test
    void every_verification_reads_again_without_any_cache() {
        AtomicInteger reads = new AtomicInteger();
        AgentValidator validator = validator(id -> Mono.fromSupplier(() -> {
            reads.incrementAndGet();
            return new AgentState.Present();
        }));

        validator.verify(PAT_ID).block();
        validator.verify(PAT_ID).block();

        assertThat(reads).hasValue(2);
    }
}
