package ar.edu.utn.frc.tup.p4.apigateway.security;

import ar.edu.utn.frc.tup.p4.apigateway.constants.PrincipalType;
import org.springframework.security.oauth2.jwt.Jwt;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * The identity ALREADY VALIDATED, in an immutable record. Everything that goes
 * out as a header is derived from here and only from here — never from an
 * incoming header.
 *
 * @param type                    the principal type
 * @param subject                 the subject identifier
 * @param roles                   the claimed roles
 * @param scopes                  the claimed scopes
 * @param sid                     the session id (users only)
 * @param accountStatus           the account status (users only)
 * @param passwordChangeRequired  whether a password change is pending (users only)
 * @param onboardingPending       whether onboarding is pending (users only)
 * @param onBehalfOf              the original requester for service tokens
 * @param attemptId               the attempt identifier for assessment tokens
 * @param clientId                the agent client id (agent tokens only)
 * @param patId                   the personal access token id (agent tokens only)
 */
// The javadoc here needs one @param per component or dependency, which
// Checkstyle requires and PMD then counts as an oversized comment. Suppressed
// rather than trimmed: dropping the tags only moves the complaint.
@SuppressWarnings("PMD.CommentSize")
public record PrincipalContext(PrincipalType type, String subject, List<String> roles,
                               List<String> scopes, String sid, String accountStatus,
                               Boolean passwordChangeRequired, Boolean onboardingPending,
                               String onBehalfOf, String attemptId,
                               String clientId, String patId) {

    /**
     * Builds a principal context from an already validated JWT.
     *
     * @param jwt the validated token
     * @return the principal context
     */
    public static PrincipalContext from(Jwt jwt) {
        PrincipalType type = PrincipalType.from(jwt.getClaimAsString("type"));
        return switch (type) {
            case USER -> personContext(jwt, type);
            case SERVICE -> serviceContext(jwt, type);
            case ASSESSMENT -> assessmentContext(jwt, type);
            case AGENT -> agentContext(jwt, type);
        };
    }

    private static PrincipalContext personContext(Jwt jwt, PrincipalType type) {
        List<String> roles = normalize(jwt.getClaimAsStringList("roles"));
        return new PrincipalContext(type, jwt.getSubject(), roles, List.of(),
                jwt.getClaimAsString("sid"), jwt.getClaimAsString("est"),
                booleanClaim(jwt, "pwd"), booleanClaim(jwt, "onb"), null, null, null, null);
    }

    private static PrincipalContext serviceContext(Jwt jwt, PrincipalType type) {
        List<String> roles = normalize(jwt.getClaimAsStringList("roles"));
        return new PrincipalContext(type, jwt.getSubject(), roles, scopes(jwt),
                null, null, null, null, jwt.getClaimAsString("on_behalf_of"), null, null, null);
    }

    private static PrincipalContext assessmentContext(Jwt jwt, PrincipalType type) {
        return new PrincipalContext(type, jwt.getSubject(), List.of(), scopes(jwt),
                null, null, null, null, null, jwt.getClaimAsString("aid"), null, null);
    }

    private static PrincipalContext agentContext(Jwt jwt, PrincipalType type) {
        List<String> roles = normalize(jwt.getClaimAsStringList("roles"));
        return new PrincipalContext(type, jwt.getSubject(), roles, scopes(jwt),
                null, jwt.getClaimAsString("est"), booleanClaim(jwt, "pwd"), booleanClaim(jwt, "onb"),
                null, null, jwt.getClaimAsString("client_id"), jwt.getClaimAsString("pat_id"));
    }

    private static List<String> scopes(Jwt jwt) {
        return normalize(Arrays.asList(
                Optional.ofNullable(jwt.getClaimAsString("scope")).orElse("").split("[\\s,]+")));
    }

    /** DEC-05: comma with no space, no empties, no duplicates, no trailing comma. */
    public String rolesHeader() {
        return String.join(",", roles);
    }

    /** DEC-05: roles (MS) FIRST, then the scopes. Stable order. */
    public String scopesHeader() {
        return Stream.concat(roles.stream(), scopes.stream())
                .distinct()
                .reduce((a, b) -> a + "," + b)
                .orElse("");
    }

    /** Assessment scopes only, in stable CSV form without roles. */
    public String assessmentScopesHeader() {
        return String.join(",", scopes);
    }

    /** Agent scopes only, in stable CSV form without roles. */
    public String agentScopesHeader() {
        return String.join(",", scopes);
    }

    /**
     * Reads a boolean claim without assuming its JSON type. If users-service
     * emits {@code "true"} (string) instead of {@code true}, the generic
     * {@code jwt.getClaim("pwd")} throws {@code ClassCastException} and the
     * gateway answers 500 because of an innocent change by the other team.
     * Unknown or missing type -> null (the caller decides).
     */
    public static Boolean booleanClaim(Jwt jwt, String claim) {
        Object v = jwt.getClaims().get(claim);
        return switch (v) {
            case null -> null;
            case Boolean b -> b;
            case String s -> "true".equalsIgnoreCase(s.trim()) ? Boolean.TRUE
                    : "false".equalsIgnoreCase(s.trim()) ? Boolean.FALSE : null;
            case Number n -> n.intValue() != 0;
            default -> null;
        };
    }

    private static List<String> normalize(List<String> values) {
        if (values == null) {
            return List.of();
        }
        return values.stream()
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(v -> !v.isEmpty())
                .distinct()
                .toList();
    }
}
