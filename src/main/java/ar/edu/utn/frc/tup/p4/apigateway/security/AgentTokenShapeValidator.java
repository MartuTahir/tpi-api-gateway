package ar.edu.utn.frc.tup.p4.apigateway.security;

import ar.edu.utn.frc.tup.p4.apigateway.constants.PrincipalType;
import ar.edu.utn.frc.tup.p4.apigateway.filters.OrganizationIds;
import org.springframework.security.oauth2.jwt.Jwt;

import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Validates the claims and bearer channel of an agent token. Agent tokens
 * travel only in the header and carry exactly the role PROFESSOR, a mandatory
 * organization, a PAT id and a closed set of agent scopes.
 */
public final class AgentTokenShapeValidator {

    /** The single audience an agent token is issued for. */
    public static final String AUDIENCE = "api-gateway";
    /** The only role an agent token may carry. */
    public static final String ROLE = "PROFESSOR";
    /** Scope that allows read-only routes and dry runs. */
    public static final String SCOPE_READ = "agent.read";
    /** Scope that allows writes that stay in draft. */
    public static final String SCOPE_DRAFT = "agent.draft";
    /** Scope that allows rubric writes (phase 2, disabled in v1). */
    public static final String SCOPE_RUBRIC_WRITE = "agent.rubric.write";
    /** Scope that allows student names and statuses (opt-in only). */
    public static final String SCOPE_ROSTER_READ = "agent.roster.read";
    /** Closed catalogue of agent scopes. */
    public static final Set<String> SCOPE_CATALOG = Set.of(SCOPE_READ, SCOPE_DRAFT, SCOPE_RUBRIC_WRITE,
            SCOPE_ROSTER_READ);
    /** Longest lifetime an agent token may declare. */
    public static final Duration MAX_LIFETIME = Duration.ofSeconds(900);

    /** Shape of the client id. */
    private static final Pattern CLIENT_ID = Pattern.compile("^[a-z0-9][a-z0-9._-]{0,63}$");
    /** Separates OAuth-style whitespace scopes and comma-delimited scope values. */
    private static final Pattern SCOPE_SEPARATOR = Pattern.compile("[\\s,]+");

    /**
     * Validated agent claims.
     * @param subject professor id
     * @param organizationId organization UUID
     * @param patId PAT UUID
     * @param clientId client id
     * @param scopes scopes
     */
    public record AgentClaims(String subject, String organizationId, String patId,
                              String clientId, List<String> scopes) {
    }

    /**
     * Result of checking the agent claim shape and bearer channel.
     *
     * @param claims validated claims, or {@code null} when rejected
     * @param reason stable rejection reason, or {@code null} when valid
     */
    public record Result(AgentClaims claims, String reason) {

        /** @return whether all required claims are valid */
        public boolean valid() {
            return claims != null;
        }
    }

    /**
     * Validates an already decoded JWT for the agent principal contract.
     *
     * @param jwt decoded token
     * @param channel bearer channel recorded by the converter
     * @return validated claims or a stable English rejection reason
     */
    public static Result validate(Jwt jwt, CookieOrHeaderBearerConverter.Channel channel) {
        if (!PrincipalType.AGENT.matches(stringClaim(jwt, "type"))) {
            return invalid("claim-invalid-type");
        }
        if (channel != CookieOrHeaderBearerConverter.Channel.HEADER) {
            return invalid("agent-via-cookie");
        }
        String subject = jwt.getSubject();
        if (subject == null || subject.isBlank()) {
            return invalid("claim-missing-sub");
        }
        String organizationId = OrganizationIds.canonical(jwt.getClaims().get("org_id"));
        if (organizationId == null) {
            return invalid("claim-invalid-org");
        }
        String patId = stringClaim(jwt, "pat_id");
        if (!isCanonicalUuid(patId)) {
            return invalid("claim-invalid-pat-id");
        }
        String clientId = stringClaim(jwt, "client_id");
        if (clientId == null || !CLIENT_ID.matcher(clientId).matches()) {
            return invalid("claim-missing-client-id");
        }
        Optional<List<String>> scopes = parseScopes(stringClaim(jwt, "scope"));
        if (scopes.isEmpty()) {
            return invalid("claim-invalid-scope");
        }
        if (!List.of(ROLE).equals(jwt.getClaimAsStringList("roles"))) {
            return invalid("claim-invalid-roles");
        }
        if (!AUDIENCE.equals(AssessmentAudienceClaimReader.singleStringAudience(jwt).orElse(null))) {
            return invalid("claim-invalid-aud");
        }
        String reason = validateRemaining(jwt);
        if (reason != null) {
            return invalid(reason);
        }
        return new Result(new AgentClaims(subject, organizationId, patId, clientId, scopes.get()), null);
    }

    private static String validateRemaining(Jwt jwt) {
        String jti = stringClaim(jwt, "jti");
        if (jti == null || jti.isBlank()) {
            return "claim-missing-jti";
        }
        Instant issuedAt = numericDate(jwt.getClaims().get("iat"));
        if (issuedAt == null) {
            return "claim-invalid-iat";
        }
        Instant expiresAt = numericDate(jwt.getClaims().get("exp"));
        if (expiresAt == null || !expiresAt.isAfter(issuedAt)
                || Duration.between(issuedAt, expiresAt).compareTo(MAX_LIFETIME) > 0) {
            return "claim-invalid-exp";
        }
        String est = stringClaim(jwt, "est");
        if (est == null || est.isBlank() || PrincipalContext.booleanClaim(jwt, "pwd") == null
                || PrincipalContext.booleanClaim(jwt, "onb") == null) {
            return "claim-missing-account-state";
        }
        return null;
    }

    private static boolean isCanonicalUuid(String value) {
        if (value == null || value.isBlank()) {
            return false;
        }
        try {
            return UUID.fromString(value).toString().equals(value);
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private static String stringClaim(Jwt jwt, String name) {
        Object value = jwt.getClaims().get(name);
        return value instanceof String string ? string : null;
    }

    private static Optional<List<String>> parseScopes(String value) {
        if (value == null || value.isBlank()) {
            return Optional.empty();
        }
        Set<String> scopes = new LinkedHashSet<>();
        for (String scope : SCOPE_SEPARATOR.split(value.trim())) {
            if (!SCOPE_CATALOG.contains(scope)) {
                return Optional.empty();
            }
            scopes.add(scope);
        }
        return scopes.isEmpty() ? Optional.empty() : Optional.of(List.copyOf(scopes));
    }

    private static Instant numericDate(Object value) {
        try {
            if (value instanceof Instant instant) {
                return instant;
            }
            if (value instanceof Date date) {
                return date.toInstant();
            }
            if (value instanceof Number number) {
                double numericValue = number.doubleValue();
                long epochSeconds = number.longValue();
                if (!Double.isFinite(numericValue) || numericValue != epochSeconds) {
                    return null;
                }
                return Instant.ofEpochSecond(epochSeconds);
            }
        } catch (DateTimeException | ArithmeticException ex) {
            return null;
        }
        return null;
    }

    private static Result invalid(String reason) {
        return new Result(null, reason);
    }

    private AgentTokenShapeValidator() {
    }
}
