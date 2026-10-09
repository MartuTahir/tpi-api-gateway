package ar.edu.utn.frc.tup.p4.apigateway.repository;

import reactor.core.publisher.Mono;

/** Reads the active-state key for an assessment attempt. */
public interface AssessmentRepository {

    /** Distinguishes a live key, a missing key, and an unavailable store. */
    sealed interface AssessmentState {

        /** A key exists; its value is owned by the issuer and is not interpreted here. */
        record Present() implements AssessmentState {
        }

        /** No key exists for the attempt. */
        record Absent() implements AssessmentState {
        }

        /**
         * Redis could not answer the read.
         *
         * @param cause read failure
         */
        record Unavailable(Throwable cause) implements AssessmentState {
        }
    }

    /**
     * Reads the exact assessment key.
     *
     * @param attemptId canonical attempt UUID
     * @return present, absent, or unavailable state
     */
    Mono<AssessmentState> findAttempt(String attemptId);
}
