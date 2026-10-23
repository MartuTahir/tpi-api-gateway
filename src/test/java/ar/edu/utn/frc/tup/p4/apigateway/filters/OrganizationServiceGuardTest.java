package ar.edu.utn.frc.tup.p4.apigateway.filters;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.GatewayRoutingProperties;
import ar.edu.utn.frc.tup.p4.apigateway.config.properties.OrganizationProperties;
import ar.edu.utn.frc.tup.p4.apigateway.repository.OrganizationStateRepository;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.security.oauth2.jwt.Jwt;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/** A person without an organization only reaches the platform namespaces. */
class OrganizationServiceGuardTest {

    private final OrganizationServiceGuard guard = new OrganizationServiceGuard(
            mock(OrganizationProperties.class), mock(GatewayRoutingProperties.class),
            mock(OrganizationStateRepository.class));

    private boolean passes(String path) {
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.get(path));
        exchange.getAttributes().put(PrivateRouteGuard.ATTR_JWT, Jwt.withTokenValue("token")
                .header("alg", "none").subject("person-1").claim("type", "user").build());
        AtomicBoolean chained = new AtomicBoolean();
        GatewayFilterChain chain = ignored -> {
            chained.set(true);
            return Mono.empty();
        };

        StepVerifier.create(guard.filter(exchange, chain)).verifyComplete();

        if (!chained.get()) {
            assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        }
        return chained.get();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/api/llm/admin/consumption", "/api/llm/admin/gateway/usage", "/api/llm/admin/providers",
            "/api/llm/admin/evaluator-models", "/api/llm/admin/moderation/policy",
            "/api/notifications/admin/notification-categories", "/api/backoffice/audit"})
    void a_platform_account_reaches_the_platform_admin_prefixes(String path) {
        assertThat(passes(path)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/api/llm/courses/1/rubrics", "/api/llm/me/ai-budget", "/api/llm/administrator",
            "/api/llm/adminx/consumption", "/api/notifications/chat/conversations"})
    void a_platform_account_does_not_reach_organization_routes(String path) {
        assertThat(passes(path)).isFalse();
    }
}
