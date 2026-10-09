package ar.edu.utn.frc.tup.p4.apigateway.security;

import ar.edu.utn.frc.tup.p4.apigateway.constants.PrincipalType;
import org.springframework.security.oauth2.jwt.Jwt;

import java.time.DateTimeException;
import java.time.Instant;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/** Validates required assessment token claims without reading or propagating roles. */
public final class AssessmentTokenShapeValidator {

    /** Closed set of scopes admitted for assessment principals. */
    private static final Set<String> ALLOWED_SCOPES = Set.of(
            "assessment.ingest", "assessment.git", "assessment.ai", "assessment.submit");
    /** Separates OAuth-style whitespace scopes and comma-delimited scope values. */
    private static final Pattern SCOPE_SEPARATOR = Pattern.compile("[\\s,]+");

    /**
     * Validated assessment claims needed by the admission and identity layers.
     *
     * @param subject JWT subject
     * @param attemptId canonical attempt UUID
     * @param scopes validated assessment scopes
     * @param audience single destination service id
     */
    public record AssessmentClaims(String subject, String attemptId, List<String> scopes,
                                   String audience) {
    }

    /**
     * Result of checking the assessment claim shape and bearer channel.
     *
     * @param claims validated claims, or {@code null} when rejected
     * @param reason stable rejection reason, or {@code null} when valid
     */
    public record Result(AssessmentClaims claims, String reason) {

        /** @return whether all required claims are valid */
        public boolean valid() {
            return claims != null;
        }
    }

    /**
     * Validates an already decoded JWT for the assessment principal contract.
     *
     * @param jwt decoded token
     * @param channel bearer channel recorded by the converter
     * @return validated claims or a stable English rejection reason
     */
    public static Result validate(Jwt jwt, CookieOrHeaderBearerConverter.Channel channel) {
        String principalError = validatePrincipal(jwt, channel);
        return principalError == null ? validateClaims(jwt) : invalid(principalError);
    }

    private static String validatePrincipal(Jwt jwt,
                                           CookieOrHeaderBearerConverter.Channel channel) {
        if (!PrincipalType.ASSESSMENT.matches(stringClaim(jwt, "type"))) {
            return "claim-invalid-type";
        }
        if (channel != CookieOrHeaderBearerConverter.Channel.HEADER) {
            return "assessment-via-cookie";
        }
        return null;
    }

    private static Result validateClaims(Jwt jwt) {
        String subject = jwt.getSubject();
        if (subject == null || subject.isBlank()) {
            return invalid("claim-missing-sub");
        }
        String attemptId = stringClaim(jwt, "aid");
        String attemptError = validateAttemptId(attemptId);
        if (attemptError != null) {
            return invalid(attemptError);
        }
        String jti = stringClaim(jwt, "jti");
        if (jti == null || jti.isBlank()) {
            return invalid("claim-missing-jti");
        }
        Optional<List<String>> scopes = parseScopes(stringClaim(jwt, "scope"));
        if (scopes.isEmpty()) {
            return invalid("claim-invalid-scope");
        }
        Optional<String> audience = AssessmentAudienceClaimReader.singleStringAudience(jwt);
        if (audience.isEmpty()) {
            return invalid("claim-invalid-aud");
        }
        String timeError = validateTimes(jwt);
        if (timeError != null) {
            return invalid(timeError);
        }

        return new Result(new AssessmentClaims(subject, attemptId, scopes.get(),
                audience.get()), null);
    }

    private static String validateAttemptId(String attemptId) {
        if (attemptId == null || attemptId.isBlank()) {
            return "claim-missing-aid";
        }
        try {
            return UUID.fromString(attemptId).toString().equals(attemptId)
                    ? null : "claim-invalid-aid";
        } catch (IllegalArgumentException ex) {
            return "claim-invalid-aid";
        }
    }

    private static String validateTimes(Jwt jwt) {
        Instant issuedAt = numericDate(jwt.getClaims().get("iat"));
        if (issuedAt == null) {
            return "claim-invalid-iat";
        }
        Instant expiresAt = numericDate(jwt.getClaims().get("exp"));
        if (expiresAt == null || !expiresAt.isAfter(issuedAt)) {
            return "claim-invalid-exp";
        }
        return null;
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
            if (!ALLOWED_SCOPES.contains(scope)) {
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

    private AssessmentTokenShapeValidator() {
    }
}
