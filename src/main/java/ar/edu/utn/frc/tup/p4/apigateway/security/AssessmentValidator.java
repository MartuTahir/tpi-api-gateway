package ar.edu.utn.frc.tup.p4.apigateway.security;

import ar.edu.utn.frc.tup.p4.apigateway.repository.AssessmentRepository;
import ar.edu.utn.frc.tup.p4.apigateway.repository.AssessmentRepository.AssessmentState;
import ar.edu.utn.frc.tup.p4.apigateway.config.properties.AssessmentProperties;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/** Converts the uncached assessment Redis read into an admission decision. */
@Component
public class AssessmentValidator {

    /** Decision produced by the Redis read. */
    public enum Decision { ACTIVE, REVOKED, UNVERIFIABLE }

    /** Repository that performs one uncached read for each verification. */
    private final AssessmentRepository assessments;
    /** Read timeout and 503 retry delay. */
    private final AssessmentProperties properties;

    /**
     * Creates the assessment validator.
     *
     * @param repository assessment Redis repository
     * @param assessmentProperties timeout and retry configuration
     */
    public AssessmentValidator(AssessmentRepository repository,
                               AssessmentProperties assessmentProperties) {
        this.assessments = repository;
        this.properties = assessmentProperties;
    }

    /**
     * Reads current attempt state on every subscription, with a bounded deadline.
     *
     * @param attemptId canonical assessment id
     * @return active, revoked, or unverifiable decision
     */
    public Mono<Decision> verify(String attemptId) {
        return assessments.findAttempt(attemptId)
                .timeout(properties.readTimeout())
                .map(state -> switch (state) {
                    case AssessmentState.Present ignored -> Decision.ACTIVE;
                    case AssessmentState.Absent ignored -> Decision.REVOKED;
                    case AssessmentState.Unavailable ignored -> Decision.UNVERIFIABLE;
                })
                .defaultIfEmpty(Decision.UNVERIFIABLE)
                .onErrorReturn(Decision.UNVERIFIABLE);
    }

    /** @return the retry delay advertised when Redis cannot be checked */
    public java.time.Duration retryAfter() {
        return properties.retryAfter();
    }
}
