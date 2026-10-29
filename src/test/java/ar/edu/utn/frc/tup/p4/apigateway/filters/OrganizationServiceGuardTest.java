package ar.edu.utn.frc.tup.p4.apigateway.filters;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.GatewayRoutingProperties;
import ar.edu.utn.frc.tup.p4.apigateway.config.properties.OrganizationProperties;
import ar.edu.utn.frc.tup.p4.apigateway.repository.OrganizationStateRepository;
import ar.edu.utn.frc.tup.p4.apigateway.repository.OrganizationStateRepository.OrganizationState;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.security.oauth2.jwt.Jwt;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** A person without an organization only reaches the platform namespaces. */
class OrganizationServiceGuardTest {

    private static final String ORG_ID = "33333333-3333-4333-8333-333333333333";
    private static final String REJECTIONS_METRIC = "gateway.organization.service.guard.rejections";
    private static final String USERS_SEGMENT = "users";

    private final OrganizationServiceGuard guard = new OrganizationServiceGuard(
            mock(OrganizationProperties.class), mock(GatewayRoutingProperties.class),
            mock(OrganizationStateRepository.class), new SimpleMeterRegistry());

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

    @ParameterizedTest
    @ValueSource(strings = {
            "/api/practical-challenge/assessment/git/info/refs",
            "/api/practical-challenge/challenges/11111111-1111-4111-8111-111111111111/git-local/authorizations"
    })
    void special_transport_routes_use_the_public_segment_from_their_path(String path) {
        OrganizationProperties organizations = new OrganizationProperties(
                Map.of(ORG_ID, List.of("practical-challenge")), List.of());
        OrganizationStateRepository states = mock(OrganizationStateRepository.class);
        when(states.findOrganizationState(ORG_ID)).thenReturn(Mono.just(new OrganizationState.Active()));
        OrganizationServiceGuard routeGuard = new OrganizationServiceGuard(organizations,
                new GatewayRoutingProperties(List.of("practical-challenge-service"), "-service", "/api"), states,
                new SimpleMeterRegistry());
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.get(path));
        exchange.getAttributes().put(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR,
                Route.async().id("special-transport").predicate(ignored -> true)
                        .uri(URI.create("lb://practical-challenge-service")).build());
        exchange.getAttributes().put(PrivateRouteGuard.ATTR_JWT, Jwt.withTokenValue("token")
                .header("alg", "none").subject("person-1")
                .claim("type", "user").claim("org_id", ORG_ID).build());
        AtomicBoolean chained = new AtomicBoolean();

        StepVerifier.create(routeGuard.filter(exchange, ignored -> {
            chained.set(true);
            return Mono.empty();
        })).verifyComplete();

        assertThat(chained.get()).isTrue();
    }

    @Test
    void active_organization_without_static_entry_uses_default_service_list() {
        GuardResult result = organizationRequest(
                new OrganizationProperties(Map.of(), List.of("users")),
                new OrganizationState.Active());

        assertThat(result.chained()).isTrue();
        assertThat(result.rejections("service-disabled")).isZero();
    }

    @Test
    void organization_with_unknown_status_is_rejected_even_when_default_services_are_configured() {
        GuardResult result = organizationRequest(
                new OrganizationProperties(Map.of(), List.of("users")),
                new OrganizationState.Unavailable(new IllegalStateException("Organization status is missing")));

        assertThat(result.chained()).isFalse();
        assertThat(result.status()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(result.rejections("status-missing")).isEqualTo(1);
        assertThat(result.responseBody()).contains("No se pudo verificar la organización");
        assertThat(result.retryAfter()).isEqualTo("5");
    }

    @Test
    void suspended_organization_is_rejected_even_when_default_services_are_configured() {
        GuardResult result = organizationRequest(
                new OrganizationProperties(Map.of(), List.of("users")),
                new OrganizationState.Suspended());

        assertThat(result.chained()).isFalse();
        assertThat(result.status()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(result.rejections("suspended")).isEqualTo(1);
        assertThat(result.responseBody()).contains("Volvé a iniciar sesión cuando la organización se reactive.");
    }

    @Test
    void disabled_service_keeps_the_generic_not_found_response_and_records_its_reason() {
        GuardResult result = organizationRequest(
                new OrganizationProperties(Map.of(ORG_ID, List.of()), List.of()),
                new OrganizationState.Active());

        assertThat(result.chained()).isFalse();
        assertThat(result.status()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(result.rejections("service-disabled")).isEqualTo(1);
        assertThat(result.responseBody()).contains("\"detail\":\"The requested route does not exist.\"");
    }

    @Test
    void unknown_route_keeps_the_generic_not_found_response_and_records_its_reason() {
        GuardResult result = organizationRequest(
                new OrganizationProperties(Map.of(ORG_ID, List.of(USERS_SEGMENT)), List.of()),
                new OrganizationState.Active(), false);

        assertThat(result.chained()).isFalse();
        assertThat(result.status()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(result.rejections("route-unknown")).isEqualTo(1);
        assertThat(result.responseBody()).contains("\"detail\":\"The requested route does not exist.\"");
    }

    private static GuardResult organizationRequest(OrganizationProperties organizations,
                                                  OrganizationState state) {
        return organizationRequest(organizations, state, true);
    }

    private static GuardResult organizationRequest(OrganizationProperties organizations,
                                                   OrganizationState state, boolean routeKnown) {
        OrganizationStateRepository states = mock(OrganizationStateRepository.class);
        when(states.findOrganizationState(ORG_ID)).thenReturn(Mono.just(state));
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        OrganizationServiceGuard routeGuard = new OrganizationServiceGuard(organizations,
                new GatewayRoutingProperties(List.of("users-service"), "-service", "/api"), states, registry);
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/users/me"));
        if (routeKnown) {
            exchange.getAttributes().put(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR,
                    Route.async().id("users").predicate(ignored -> true)
                            .uri(URI.create("lb://users-service")).build());
        }
        exchange.getAttributes().put(PrivateRouteGuard.ATTR_JWT, Jwt.withTokenValue("token")
                .header("alg", "none").subject("person-1")
                .claim("type", "user").claim("org_id", ORG_ID).build());
        AtomicBoolean chained = new AtomicBoolean();

        StepVerifier.create(routeGuard.filter(exchange, ignored -> {
            chained.set(true);
            return Mono.empty();
        })).verifyComplete();

        String body = chained.get() ? null : exchange.getResponse().getBodyAsString().block();
        String retryAfter = exchange.getResponse().getHeaders().getFirst(HttpHeaders.RETRY_AFTER);
        return new GuardResult(chained.get(), exchange.getResponse().getStatusCode(), body, retryAfter, registry);
    }

    private record GuardResult(boolean chained, HttpStatusCode status, String responseBody,
                               String retryAfter, SimpleMeterRegistry registry) {

        private double rejections(String reason) {
            var counter = registry.find(REJECTIONS_METRIC).tag("reason", reason).counter();
            return counter == null ? 0 : counter.count();
        }
    }
}
