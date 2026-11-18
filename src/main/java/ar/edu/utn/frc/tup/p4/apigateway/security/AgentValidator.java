package ar.edu.utn.frc.tup.p4.apigateway.security;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.AgentProperties;
import ar.edu.utn.frc.tup.p4.apigateway.repository.AgentRepository;
import ar.edu.utn.frc.tup.p4.apigateway.repository.AgentRepository.AgentState;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

import java.time.Duration;

/** Converts the uncached agent Redis read into an admission decision. */
@Component
public class AgentValidator {

    /** Decision produced by the Redis read. */
    public enum Decision { ACTIVE, REVOKED, UNVERIFIABLE }

    /** Repository that performs one uncached read for each verification. */
    private final AgentRepository agents;
    /** Read timeout and 503 retry delay. */
    private final AgentProperties properties;

    /**
     * Creates the agent validator.
     *
     * @param repository agent Redis repository
     * @param agentProperties timeout and retry configuration
     */
    public AgentValidator(AgentRepository repository, AgentProperties agentProperties) {
        this.agents = repository;
        this.properties = agentProperties;
    }

    /**
     * Reads the current token state on every subscription, with a bounded deadline.
     * A missing key means revoked or expired; any failure means unverifiable and
     * the caller must fail closed.
     *
     * @param patId canonical personal access token id
     * @return active, revoked, or unverifiable decision
     */
    public Mono<Decision> verify(String patId) {
        return agents.findToken(patId)
                .timeout(properties.readTimeout())
                .map(state -> switch (state) {
                    case AgentState.Present ignored -> Decision.ACTIVE;
                    case AgentState.Absent ignored -> Decision.REVOKED;
                    case AgentState.Unavailable ignored -> Decision.UNVERIFIABLE;
                })
                .defaultIfEmpty(Decision.UNVERIFIABLE)
                .onErrorReturn(Decision.UNVERIFIABLE);
    }

    /** @return the retry delay advertised when Redis cannot be checked */
    public Duration retryAfter() {
        return properties.retryAfter();
    }
}
