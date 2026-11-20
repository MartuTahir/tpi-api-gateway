package ar.edu.utn.frc.tup.p4.apigateway.repository;

import reactor.core.publisher.Mono;

/** Reads the active-state key of an agent personal access token. */
public interface AgentRepository {

    /** Distinguishes a live key, a missing key, and an unavailable store. */
    sealed interface AgentState {

        /** A key exists; its value is owned by the issuer and is not interpreted here. */
        record Present() implements AgentState {
        }

        /** No key exists for the token. */
        record Absent() implements AgentState {
        }

        /**
         * Redis could not answer the read.
         *
         * @param cause read failure
         */
        record Unavailable(Throwable cause) implements AgentState {
        }
    }

    /**
     * Reads the exact agent key.
     *
     * @param patId canonical personal access token UUID
     * @return present, absent, or unavailable state
     */
    Mono<AgentState> findToken(String patId);
}
