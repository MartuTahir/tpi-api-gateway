package ar.edu.utn.frc.tup.p4.apigateway.security;

import ar.edu.utn.frc.tup.p4.apigateway.constants.PrincipalType;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;

import java.time.Instant;

/**
 * Timestamp validation that tells an expired agent JWT apart from any other
 * rejected token. Persons and services keep the stock behaviour; only a token
 * of type {@code agent} whose {@code exp} has passed gets the distinct error
 * {@link #EXPIRED_ERROR_CODE}, so the entry point can answer
 * {@code agent-token-expired} and the client knows to exchange again.
 */
@SuppressWarnings("PMD.AtLeastOneConstructor")
public final class AgentAwareTimestampValidator implements OAuth2TokenValidator<Jwt> {

    /** OAuth2 error code carried by the validation failure of an expired agent token. */
    public static final String EXPIRED_ERROR_CODE = "agent_token_expired";

    /** The stock validator, with its default clock skew. */
    private final JwtTimestampValidator delegate = new JwtTimestampValidator();

    @Override
    public OAuth2TokenValidatorResult validate(Jwt jwt) {
        OAuth2TokenValidatorResult result = delegate.validate(jwt);
        if (!result.hasErrors() || !PrincipalType.AGENT.matches(jwt.getClaimAsString("type"))) {
            return result;
        }
        Instant exp = jwt.getExpiresAt();
        if (exp != null && !exp.isAfter(Instant.now())) {
            return OAuth2TokenValidatorResult.failure(new OAuth2Error(EXPIRED_ERROR_CODE,
                    "The agent token is expired.", null));
        }
        return result;
    }
}
