package ar.edu.utn.frc.tup.p4.apigateway.security;

import ar.edu.utn.frc.tup.p4.apigateway.support.AgentJwts;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class AgentAwareTimestampValidatorTest {

    private final AgentAwareTimestampValidator validator = new AgentAwareTimestampValidator();

    private Jwt expired(String type) {
        Instant now = Instant.now();
        return Jwt.withTokenValue("t").header("alg", "RS256").claim("type", type)
                .issuedAt(now.minusSeconds(700)).expiresAt(now.minusSeconds(120)).build();
    }

    @Test
    void a_live_agent_token_passes() {
        assertThat(validator.validate(AgentJwts.valid("agent.read")).hasErrors()).isFalse();
    }

    @Test
    void an_expired_agent_token_fails_with_the_distinct_error_code() {
        OAuth2TokenValidatorResult result = validator.validate(expired("agent"));

        assertThat(result.getErrors()).extracting("errorCode")
                .containsExactly(AgentAwareTimestampValidator.EXPIRED_ERROR_CODE);
    }

    @Test
    void an_expired_person_token_keeps_the_stock_error() {
        OAuth2TokenValidatorResult result = validator.validate(expired("user"));

        assertThat(result.getErrors()).extracting("errorCode")
                .doesNotContain(AgentAwareTimestampValidator.EXPIRED_ERROR_CODE).isNotEmpty();
    }
}
