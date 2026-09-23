package ar.edu.utn.frc.tup.p4.apigateway.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimNames;

/**
 * DEC-07 + DEC-44 - `users-service` is a LOGICAL NAME, not a URL: that is why
 * `issuer-uri` is NOT used (Spring treats it as a URL and runs OIDC discovery
 * against it).
 *
 * What this validator adds over a bare JwtClaimValidator is the LOG: it names
 * the claim that failed, which turns "everything gives 401" into a grep.
 */
public class IssuerValidator implements OAuth2TokenValidator<Jwt> {

    /** Logs every rejected token with the claim that failed. */
    private static final Logger LOG = LoggerFactory.getLogger(IssuerValidator.class);

    /** The issuer every accepted token must declare. */
    private final String expected;

    /**
     * Creates a validator for the given issuer.
     *
     * @param expectedIssuer the issuer every accepted token must declare
     */
    public IssuerValidator(String expectedIssuer) {
        this.expected = expectedIssuer;
    }

    /**
     * Accepts the token only if its {@code iss} claim matches the expected one.
     *
     * @param jwt the decoded token
     * @return success, or an {@code invalid_token} failure
     */
    @Override
    public OAuth2TokenValidatorResult validate(Jwt jwt) {
        String iss = jwt.getClaimAsString(JwtClaimNames.ISS);

        if (iss == null) {
            LOG.warn("JWT_REJECTED reason=claim-missing claim=iss");
            return failure("Token does not declare an issuer.");
        }
        if (!expected.equals(iss)) {
            LOG.warn("JWT_REJECTED reason=claim-invalid claim=iss expected={} received={}",
                    expected, iss);
            return failure("Unrecognized issuer.");
        }
        return OAuth2TokenValidatorResult.success();
    }

    private OAuth2TokenValidatorResult failure(String description) {
        // The `description` does NOT name the claim: that stays in the log.
        return OAuth2TokenValidatorResult.failure(
                new OAuth2Error("invalid_token", description, null));
    }
}
