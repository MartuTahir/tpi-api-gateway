package ar.edu.utn.frc.tup.p4.apigateway.constants;

/**
 * Kind of principal a token represents, read from its {@code type} claim.
 */
public enum PrincipalType {

    /** Token issued for a person. */
    USER("user"),

    /** Token issued for a service through client_credentials. */
    SERVICE("service"),

    /** Token issued for one practical assessment attempt. */
    ASSESSMENT("assessment"),

    /** Token issued for an AI agent acting for one professor. */
    AGENT("agent");

    /** Value this kind writes into the {@code type} claim. */
    private final String claimValue;

    PrincipalType(String typeClaim) {
        this.claimValue = typeClaim;
    }

    /**
     * Returns the value that identifies this kind in the {@code type} claim.
     *
     * @return the claim value of this principal type
     */
    public String claim() {
        return claimValue;
    }

    /**
     * Null-safe comparison against the {@code type} claim, without exceptions.
     * A hand-written literal like {@code "User"} or {@code "SERVICE"} never
     * matches and the guard branch dies silently.
     *
     * @param value the value read from the token's {@code type} claim
     * @return {@code true} when the value identifies this principal type
     */
    public boolean matches(String value) {
        return claimValue.equals(value);
    }

    /**
     * Resolves the principal type from a raw {@code type} claim value.
     *
     * @param value the value read from the token's {@code type} claim
     * @return the matching principal type
     * @throws IllegalArgumentException when the value matches no known type
     */
    public static PrincipalType from(String value) {
        for (PrincipalType t : values()) {
            if (t.claimValue.equals(value)) {
                return t;
            }
        }
        throw new IllegalArgumentException("unknown token type: " + value);
    }
}
