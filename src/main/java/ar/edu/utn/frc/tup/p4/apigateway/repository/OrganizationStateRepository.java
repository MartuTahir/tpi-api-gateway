package ar.edu.utn.frc.tup.p4.apigateway.repository;

import reactor.core.publisher.Mono;

/** Reads live organization status from the gateway's shared Redis contract. */
public interface OrganizationStateRepository {

    /**
     * A resolved organization state. Redis errors and missing or unknown values
     * are kept distinct from an active organization so the gateway can fail closed.
     */
    sealed interface OrganizationState {

        record Active() implements OrganizationState {
        }

        record Suspended() implements OrganizationState {
        }

        /**
         * The status could not be resolved. The cause tells a missing key
         * ({@link StatusMissingException}) apart from a Redis failure or an
         * unrecognized value.
         *
         * @param cause why the state is unavailable
         */
        record Unavailable(Throwable cause) implements OrganizationState {
        }
    }

    /** Marks an {@link OrganizationState.Unavailable} caused by an absent status key. */
    final class StatusMissingException extends IllegalStateException {

        private static final long serialVersionUID = 1L;

        /** Creates the exception for an absent organization status key. */
        public StatusMissingException() {
            super("Organization status is missing");
        }
    }

    /**
     * Looks up the current status of an organization.
     *
     * @param organizationId validated organization UUID from a signed token
     * @return active, suspended, or unavailable state
     */
    Mono<OrganizationState> findOrganizationState(String organizationId);
}
