package ar.edu.utn.frc.tup.p4.apigateway.filters;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.AccountGateProperties;
import ar.edu.utn.frc.tup.p4.apigateway.web.ProblemWriter;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.security.oauth2.jwt.Jwt;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.time.Clock;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The three account gates answer the codes users-service answers from its
 * fine gates, with the account status in params.
 */
class AccountStateGuardTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final GatewayFilterChain UNREACHABLE_CHAIN =
            exchange -> Mono.error(new AssertionError("a rejecting guard must not call the chain"));

    private final AccountStateGuard guard = new AccountStateGuard(
            new AccountGateProperties(List.of("/api/users/**")), new ProblemWriter(Clock.systemUTC()));

    private Map<String, Object> reject(String est, boolean pwd, boolean onb) throws Exception {
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/cursos/mis-cursos"));
        exchange.getAttributes().put(PrivateRouteGuard.ATTR_JWT, Jwt.withTokenValue("token")
                .header("alg", "none").subject("person-1").claim("type", "user")
                .claim("est", est).claim("pwd", pwd).claim("onb", onb).build());

        StepVerifier.create(guard.filter(exchange, UNREACHABLE_CHAIN)).verifyComplete();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        return MAPPER.readValue(exchange.getResponse().getBodyAsString().block(),
                new TypeReference<Map<String, Object>>() { });
    }

    @Test
    void a_pending_account_is_USERS_PENDING_ACCOUNT_with_its_status() throws Exception {
        assertThat(reject("PENDING_COURSE", false, false))
                .containsEntry("code", "USERS_PENDING_ACCOUNT")
                .containsEntry("type", "https://tpi.utn.frc/errors/pending-account")
                .containsEntry("params", Map.of("account_status", "PENDING_COURSE"))
                // Kept at the root for the clients that read it there.
                .containsEntry("account_status", "PENDING_COURSE");
    }

    @Test
    void a_required_password_change_is_USERS_PASSWORD_CHANGE_REQUIRED() throws Exception {
        assertThat(reject("ACTIVE", true, false))
                .containsEntry("code", "USERS_PASSWORD_CHANGE_REQUIRED")
                .containsEntry("type", "https://tpi.utn.frc/errors/password-change-required")
                .containsEntry("params", Map.of("account_status", "ACTIVE"))
                .doesNotContainKey("account_status");
    }

    @Test
    void a_pending_onboarding_is_USERS_ONBOARDING_PENDING() throws Exception {
        assertThat(reject("ACTIVE", false, true))
                .containsEntry("code", "USERS_ONBOARDING_PENDING")
                .containsEntry("type", "https://tpi.utn.frc/errors/onboarding-pending")
                .containsEntry("params", Map.of("account_status", "ACTIVE"))
                .doesNotContainKey("account_status");
    }
}
