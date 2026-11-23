package ar.edu.utn.frc.tup.p4.apigateway.filters;

import ar.edu.utn.frc.tup.p4.apigateway.constants.IdentityHeaders;
import ar.edu.utn.frc.tup.p4.apigateway.support.AgentJwts;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class IdentityPropagationFilterTest {

    private static final String ORG_ID = "33333333-3333-4333-8333-333333333333";

    private final IdentityPropagationFilter filter = new IdentityPropagationFilter();

    @Test
    void service_organization_header_comes_from_the_signed_claim() {
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/users/profile/x")
                .header(IdentityHeaders.ORGANIZATION_ID, "forged-org", "duplicate-forged-org"));
        exchange.getAttributes().put(PrivateRouteGuard.ATTR_JWT, serviceToken(ORG_ID));
        ServerWebExchange forwarded = forward(exchange);

        assertThat(forwarded.getRequest().getHeaders().get(IdentityHeaders.ORGANIZATION_ID))
                .containsExactly(ORG_ID);
    }

    @Test
    void a_forged_person_organization_header_is_replaced_with_the_person_claim() {
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/users/me")
                .header(IdentityHeaders.ORGANIZATION_ID, "forged-org"));
        exchange.getAttributes().put(PrivateRouteGuard.ATTR_JWT, userToken(ORG_ID));
        ServerWebExchange forwarded = forward(exchange);

        assertThat(forwarded.getRequest().getHeaders().get(IdentityHeaders.ORGANIZATION_ID))
                .containsExactly(ORG_ID);
    }

    @Test
    void a_forged_service_organization_header_is_removed_when_the_claim_is_missing() {
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/users/internal/authz")
                .header(IdentityHeaders.ORGANIZATION_ID, "forged-org"));
        exchange.getAttributes().put(PrivateRouteGuard.ATTR_JWT, serviceToken(null));
        ServerWebExchange forwarded = forward(exchange);

        assertThat(forwarded.getRequest().getHeaders().get(IdentityHeaders.ORGANIZATION_ID)).isNull();
    }

    @Test
    void a_non_uuid_service_claim_does_not_become_an_identity_header() {
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/users/internal/authz"));
        exchange.getAttributes().put(PrivateRouteGuard.ATTR_JWT, serviceToken("not-a-uuid"));
        ServerWebExchange forwarded = forward(exchange);

        assertThat(forwarded.getRequest().getHeaders().get(IdentityHeaders.ORGANIZATION_ID)).isNull();
    }

    @Test
    void an_uppercase_service_organization_claim_is_forwarded_in_canonical_lowercase() {
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/users/internal/authz"));
        exchange.getAttributes().put(PrivateRouteGuard.ATTR_JWT,
                serviceToken("3F2504E0-4F89-41D3-9A0C-0305E82C3301"));
        ServerWebExchange forwarded = forward(exchange);

        assertThat(forwarded.getRequest().getHeaders().get(IdentityHeaders.ORGANIZATION_ID))
                .containsExactly("3f2504e0-4f89-41d3-9a0c-0305e82c3301");
    }

    @Test
    void an_uppercase_person_organization_claim_is_forwarded_in_canonical_lowercase() {
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/users/me"));
        exchange.getAttributes().put(PrivateRouteGuard.ATTR_JWT,
                userToken("3F2504E0-4F89-41D3-9A0C-0305E82C3301"));
        ServerWebExchange forwarded = forward(exchange);

        assertThat(forwarded.getRequest().getHeaders().get(IdentityHeaders.ORGANIZATION_ID))
                .containsExactly("3f2504e0-4f89-41d3-9a0c-0305e82c3301");
    }

    @Test
    void an_agent_is_presented_as_a_professor_person_with_agent_headers_from_the_signed_token() {
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/course/course-cohorts"));
        exchange.getAttributes().put(PrivateRouteGuard.ATTR_JWT,
                AgentJwts.custom("agent.read agent.draft", b -> b.claim("org_id", ORG_ID.toUpperCase())));
        ServerWebExchange forwarded = forward(exchange);

        var headers = forwarded.getRequest().getHeaders();
        assertThat(headers.get(IdentityHeaders.PRINCIPAL_TYPE)).containsExactly("user");
        assertThat(headers.get(IdentityHeaders.USER_ID)).containsExactly(AgentJwts.PROFESSOR_ID);
        assertThat(headers.get(IdentityHeaders.USER_ROLES)).containsExactly("PROFESSOR");
        assertThat(headers.get(IdentityHeaders.ORGANIZATION_ID)).containsExactly(ORG_ID);
        assertThat(headers.get(IdentityHeaders.AGENT_CLIENT_ID)).containsExactly("claude-code");
        assertThat(headers.get(IdentityHeaders.AGENT_SCOPES)).containsExactly("agent.read,agent.draft");
        assertThat(headers.get(IdentityHeaders.SESSION_ID)).isNull();
        assertThat(headers.get(IdentityHeaders.SERVICE_ID)).isNull();
        assertThat(headers.get(IdentityHeaders.ATTEMPT_ID)).isNull();
    }

    @Test
    void forged_agent_and_identity_headers_are_replaced_for_an_agent_by_the_signed_values() {
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/course/course-cohorts")
                .header(IdentityHeaders.AGENT_CLIENT_ID, "forged-client", "forged-2")
                .header(IdentityHeaders.AGENT_SCOPES, "agent.rubric.write")
                .header(IdentityHeaders.USER_ROLES, "ADMIN")
                .header(IdentityHeaders.PRINCIPAL_TYPE, "service")
                .header(IdentityHeaders.USER_ID, "someone-else"));
        exchange.getAttributes().put(PrivateRouteGuard.ATTR_JWT, AgentJwts.valid("agent.read"));
        ServerWebExchange forwarded = forward(exchange);

        var headers = forwarded.getRequest().getHeaders();
        assertThat(headers.get(IdentityHeaders.AGENT_CLIENT_ID)).containsExactly("claude-code");
        assertThat(headers.get(IdentityHeaders.AGENT_SCOPES)).containsExactly("agent.read");
        assertThat(headers.get(IdentityHeaders.USER_ROLES)).containsExactly("PROFESSOR");
        assertThat(headers.get(IdentityHeaders.PRINCIPAL_TYPE)).containsExactly("user");
        assertThat(headers.get(IdentityHeaders.USER_ID)).containsExactly(AgentJwts.PROFESSOR_ID);
    }

    @Test
    void a_forged_roster_scope_header_never_reaches_a_service_for_a_token_without_that_scope() {
        var exchange = MockServerWebExchange.from(MockServerHttpRequest
                .get("/api/course/course-cohorts/0b1c2d3e-0000-4000-8000-000000000001/roster")
                .header(IdentityHeaders.AGENT_SCOPES, "agent.roster.read"));
        exchange.getAttributes().put(PrivateRouteGuard.ATTR_JWT, AgentJwts.valid("agent.read agent.draft"));
        ServerWebExchange forwarded = forward(exchange);

        assertThat(forwarded.getRequest().getHeaders().get(IdentityHeaders.AGENT_SCOPES))
                .containsExactly("agent.read,agent.draft");
    }

    @Test
    void forged_agent_headers_are_stripped_on_a_public_route_where_there_is_no_token() {
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/users/public/auth/login")
                .header(IdentityHeaders.AGENT_CLIENT_ID, "forged-client")
                .header(IdentityHeaders.AGENT_SCOPES, "agent.draft agent.read"));
        ServerWebExchange forwarded = forward(exchange);

        assertThat(forwarded.getRequest().getHeaders().get(IdentityHeaders.AGENT_CLIENT_ID)).isNull();
        assertThat(forwarded.getRequest().getHeaders().get(IdentityHeaders.AGENT_SCOPES)).isNull();
    }

    @Test
    void forged_agent_headers_are_stripped_for_a_person_and_a_service_too() {
        for (Jwt jwt : List.of(userToken(ORG_ID), serviceToken(ORG_ID))) {
            var exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/users/me")
                    .header(IdentityHeaders.AGENT_CLIENT_ID, "forged-client")
                    .header(IdentityHeaders.AGENT_SCOPES, "agent.draft"));
            exchange.getAttributes().put(PrivateRouteGuard.ATTR_JWT, jwt);
            ServerWebExchange forwarded = forward(exchange);

            assertThat(forwarded.getRequest().getHeaders().get(IdentityHeaders.AGENT_CLIENT_ID)).isNull();
            assertThat(forwarded.getRequest().getHeaders().get(IdentityHeaders.AGENT_SCOPES)).isNull();
        }
    }

    @Test
    void the_agent_headers_are_part_of_the_reserved_list() {
        assertThat(IdentityHeaders.RESERVED).contains("X-Agent-Client-Id", "X-Agent-Scopes");
    }

    private ServerWebExchange forward(MockServerWebExchange exchange) {
        AtomicReference<ServerWebExchange> forwarded = new AtomicReference<>();
        GatewayFilterChain chain = forwardedExchange -> {
            forwarded.set(forwardedExchange);
            return Mono.empty();
        };
        StepVerifier.create(filter.filter(exchange, chain)).verifyComplete();
        return forwarded.get();
    }

    private static Jwt serviceToken(String organizationId) {
        Jwt.Builder builder = Jwt.withTokenValue("token").header("alg", "none")
                .subject("course-service").claim("type", "service").claim("roles", List.of("MS"))
                .claim("scope", "users.profile.read");
        if (organizationId != null) {
            builder.claim("org_id", organizationId);
        }
        return builder.build();
    }

    private static Jwt userToken(String organizationId) {
        return Jwt.withTokenValue("token").header("alg", "none")
                .subject("person-1").claim("type", "user").claim("roles", List.of("ADMIN"))
                .claim("sid", "sid-1").claim("org_id", organizationId).build();
    }
}
