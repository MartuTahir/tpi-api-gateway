package ar.edu.utn.frc.tup.p4.apigateway.web;

import ar.edu.utn.frc.tup.p4.apigateway.security.AgentAwareTimestampValidator;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.jwt.JwtValidationException;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.access.AccessDeniedException;
import reactor.test.StepVerifier;

import java.time.Clock;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class SecurityProblemHandlersTest {

    private final ProblemWriter writer = new ProblemWriter(Clock.systemUTC());

    @Test
    void no_token_or_invalid_token_gives_401_not_authenticated() {
        var ex = MockServerWebExchange.from(MockServerHttpRequest.get("/api/users/me"));
        StepVerifier.create(SecurityProblemHandlers.authenticationEntryPoint(writer)
                        .commence(ex, new BadCredentialsException("invalid signature")))
                .verifyComplete();

        assertThat(ex.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        String body = ex.getResponse().getBodyAsString().block();
        assertThat(body).contains("\"type\":\"https://tpi.utn.frc/errors/not-authenticated\"")
                .contains("\"code\":\"UNAUTHENTICATED\"")
                // The internal reason does not go out in the body (DEC-44).
                .doesNotContain("invalid signature");
    }

    @Test
    void an_expired_agent_token_gives_401_agent_token_expired() {
        var ex = MockServerWebExchange.from(MockServerHttpRequest.get("/api/course/course-cohorts/me"));
        var failure = new JwtValidationException("expired", List.of(
                new OAuth2Error(AgentAwareTimestampValidator.EXPIRED_ERROR_CODE, "expired", null)));
        StepVerifier.create(SecurityProblemHandlers.authenticationEntryPoint(writer)
                        .commence(ex, new InvalidBearerTokenException("expired", failure)))
                .verifyComplete();

        assertThat(ex.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(ex.getResponse().getBodyAsString().block())
                .contains("\"type\":\"https://tpi.utn.frc/errors/agent-token-expired\"")
                .contains("\"code\":\"GATEWAY_AGENT_TOKEN_EXPIRED\"");
    }

    @Test
    void any_other_validation_failure_keeps_the_generic_401() {
        var ex = MockServerWebExchange.from(MockServerHttpRequest.get("/api/users/me"));
        var failure = new JwtValidationException("expired", List.of(new OAuth2Error("invalid_token", "x", null)));
        StepVerifier.create(SecurityProblemHandlers.authenticationEntryPoint(writer)
                        .commence(ex, new InvalidBearerTokenException("expired", failure)))
                .verifyComplete();

        assertThat(ex.getResponse().getBodyAsString().block()).contains("\"code\":\"UNAUTHENTICATED\"");
    }

    @Test
    void authenticated_without_access_gives_403_access_denied() {
        var ex = MockServerWebExchange.from(MockServerHttpRequest.get("/api/users/me"));
        StepVerifier.create(SecurityProblemHandlers.accessDeniedHandler(writer)
                        .handle(ex, new AccessDeniedException("not allowed by rule X")))
                .verifyComplete();

        assertThat(ex.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        String body = ex.getResponse().getBodyAsString().block();
        assertThat(body).contains("\"type\":\"https://tpi.utn.frc/errors/access-denied\"")
                .contains("\"code\":\"FORBIDDEN\"")
                .contains("\"status\":403")
                .doesNotContain("rule X");
    }
}
