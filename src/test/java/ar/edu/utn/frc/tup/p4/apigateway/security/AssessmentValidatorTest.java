package ar.edu.utn.frc.tup.p4.apigateway.security;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.AssessmentProperties;
import ar.edu.utn.frc.tup.p4.apigateway.repository.AssessmentRepository;
import ar.edu.utn.frc.tup.p4.apigateway.repository.AssessmentRepository.AssessmentState;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AssessmentValidatorTest {

    private static final String ATTEMPT_ID = "a3f1c2e4-77c1-4bd9-a11a-f1aaf1b2c3d4";

    private AssessmentValidator validator(AssessmentRepository repository) {
        return new AssessmentValidator(repository,
                new AssessmentProperties(Duration.ofSeconds(2), Duration.ofSeconds(5)));
    }

    @Test
    void present_and_absent_key_decisions_do_not_interpret_values() {
        AssessmentRepository repository = mock(AssessmentRepository.class);
        when(repository.findAttempt(ATTEMPT_ID)).thenReturn(Mono.just(new AssessmentState.Present()));
        StepVerifier.create(validator(repository).verify(ATTEMPT_ID))
                .expectNext(AssessmentValidator.Decision.ACTIVE).verifyComplete();

        when(repository.findAttempt(ATTEMPT_ID)).thenReturn(Mono.just(new AssessmentState.Absent()));
        StepVerifier.create(validator(repository).verify(ATTEMPT_ID))
                .expectNext(AssessmentValidator.Decision.REVOKED).verifyComplete();
    }

    @Test
    void redis_errors_and_read_timeouts_are_unverifiable() {
        AssessmentRepository repository = mock(AssessmentRepository.class);
        when(repository.findAttempt(ATTEMPT_ID))
                .thenReturn(Mono.just(new AssessmentState.Unavailable(new IllegalStateException())));
        StepVerifier.create(validator(repository).verify(ATTEMPT_ID))
                .expectNext(AssessmentValidator.Decision.UNVERIFIABLE).verifyComplete();

        when(repository.findAttempt(ATTEMPT_ID)).thenReturn(Mono.never());
        StepVerifier.withVirtualTime(() -> validator(repository).verify(ATTEMPT_ID))
                .thenAwait(Duration.ofSeconds(2))
                .expectNext(AssessmentValidator.Decision.UNVERIFIABLE)
                .verifyComplete();
    }

    @Test
    void every_subscription_reads_again_without_positive_or_negative_cache() {
        AtomicInteger reads = new AtomicInteger();
        AssessmentRepository repository = ignored -> Mono.fromSupplier(() -> {
            reads.incrementAndGet();
            return new AssessmentState.Present();
        });

        AssessmentValidator validator = validator(repository);
        StepVerifier.create(validator.verify(ATTEMPT_ID))
                .expectNext(AssessmentValidator.Decision.ACTIVE).verifyComplete();
        StepVerifier.create(validator.verify(ATTEMPT_ID))
                .expectNext(AssessmentValidator.Decision.ACTIVE).verifyComplete();

        assertThat(reads).hasValue(2);
    }
}
