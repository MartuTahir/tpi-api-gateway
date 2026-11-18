package ar.edu.utn.frc.tup.p4.apigateway.filters;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.AgentProperties;
import ar.edu.utn.frc.tup.p4.apigateway.support.AgentJwts;
import ar.edu.utn.frc.tup.p4.apigateway.web.ProblemWriter;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.security.oauth2.jwt.Jwt;
import reactor.core.publisher.Mono;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class AgentAllowlistFilterTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final List<AgentProperties.Route> ROUTES = List.of(
            new AgentProperties.Route("GET", "/api/course/course-cohorts", "agent.read", null),
            new AgentProperties.Route("GET", "/api/course/course-cohorts/{id}", "agent.read", null),
            new AgentProperties.Route("POST", "/api/course/course-cohorts", "agent.draft", null),
            new AgentProperties.Route("GET", "/api/engine-challenge/challenges/{id}", "agent.read", null),
            new AgentProperties.Route("GET", "/api/engine-challenge/challenges/authoring-parameters",
                    "agent.draft", null),
            new AgentProperties.Route("POST", "/api/practical-challenge/evaluation-rubric/validate",
                    "agent.read", 100L));

    private final AgentAllowlistFilter filter = new AgentAllowlistFilter(
            new AgentProperties(Duration.ofSeconds(2), Duration.ofSeconds(5), ROUTES),
            new ProblemWriter(Clock.systemUTC()));

    private record Outcome(boolean chained, HttpStatus status, Map<String, Object> body) {
    }

    private Outcome call(HttpMethod method, String rawPath, Jwt jwt) {
        return call(MockServerHttpRequest.method(method, URI.create(rawPath)).build(), jwt);
    }

    private Outcome call(MockServerHttpRequest request, Jwt jwt) {
        MockServerWebExchange exchange = MockServerWebExchange.from(request);
        if (jwt != null) {
            exchange.getAttributes().put(PrivateRouteGuard.ATTR_JWT, jwt);
        }
        AtomicInteger chained = new AtomicInteger();
        filter.filter(exchange, e -> {
            chained.incrementAndGet();
            return Mono.empty();
        }).block();
        Map<String, Object> body = Map.of();
        if (exchange.getResponse().getStatusCode() != null) {
            String text = exchange.getResponse().getBodyAsString().block();
            try {
                body = text == null ? Map.of() : MAPPER.readValue(text, new TypeReference<>() { });
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
        HttpStatus status = exchange.getResponse().getStatusCode() == null ? null
                : HttpStatus.valueOf(exchange.getResponse().getStatusCode().value());
        return new Outcome(chained.get() == 1, status, body);
    }

    private static Jwt agent(String scope) {
        return AgentJwts.valid(scope);
    }

    @Test
    void the_filter_sits_between_the_internal_authz_guard_and_the_organization_guard() {
        assertThat(filter.getOrder()).isEqualTo(63)
                .isGreaterThan(61).isLessThan(OrganizationServiceGuard.ORDER);
    }

    @Test
    void an_allowed_route_with_the_required_scope_goes_through() {
        assertThat(call(HttpMethod.GET, "/api/course/course-cohorts", agent("agent.read")).chained()).isTrue();
        assertThat(call(HttpMethod.GET, "/api/course/course-cohorts/42?x=1", agent("agent.read")).chained())
                .isTrue();
        assertThat(call(HttpMethod.POST, "/api/course/course-cohorts", agent("agent.draft")).chained()).isTrue();
    }

    @Test
    void a_missing_scope_is_403_with_the_reason_and_the_required_scope() {
        Outcome outcome = call(HttpMethod.POST, "/api/course/course-cohorts", agent("agent.read"));

        assertThat(outcome.chained()).isFalse();
        assertThat(outcome.status()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(outcome.body()).containsEntry("code", "FORBIDDEN")
                .containsEntry("type", "https://tpi.utn.frc/errors/access-denied")
                .containsEntry("reason", "agent-scope-missing")
                .containsEntry("required_scope", "agent.draft");
    }

    @Test
    void draft_does_not_imply_read() {
        assertThat(call(HttpMethod.GET, "/api/course/course-cohorts", agent("agent.draft")).status())
                .isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    void a_route_that_is_not_listed_is_403_agent_route_not_allowed_and_never_chained() {
        Outcome outcome = call(HttpMethod.GET, "/api/roadmap/nodes", agent("agent.read agent.draft"));

        assertThat(outcome.chained()).isFalse();
        assertThat(outcome.status()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(outcome.body()).containsEntry("reason", "agent-route-not-allowed")
                .doesNotContainKey("required_scope");
    }

    @Test
    void a_listed_path_with_an_unlisted_method_is_denied() {
        for (HttpMethod method : List.of(HttpMethod.PUT, HttpMethod.PATCH, HttpMethod.DELETE,
                HttpMethod.HEAD, HttpMethod.OPTIONS)) {
            assertThat(call(method, "/api/course/course-cohorts/42", agent("agent.read agent.draft")).chained())
                    .as(method.name()).isFalse();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/api/users/me", "/api/users/auth/agent-tokens", "/api/users/auth/agent-tokens/abc",
            "/api/users/public/auth/agent-tokens/exchange", "/api/users/me/totp/disable",
            "/api/users/auth/password/change", "/api/users/internal/authz/users/1/permissions"})
    void everything_under_users_is_denied_even_with_every_scope(String path) {
        for (HttpMethod method : List.of(HttpMethod.GET, HttpMethod.POST, HttpMethod.PUT, HttpMethod.DELETE)) {
            Outcome outcome = call(method, path, agent("agent.read agent.draft agent.rubric.write"));
            assertThat(outcome.chained()).as(method + " " + path).isFalse();
            assertThat(outcome.status()).isEqualTo(HttpStatus.FORBIDDEN);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/api/course/course-cohorts/",
            "/api/course//course-cohorts",
            "/api/course/course-cohorts;jsessionid=1",
            "/api/course/course-cohorts/42;x=1",
            "/api/course/./course-cohorts",
            "/api/course/x/../course-cohorts",
            "/api/course/course-cohorts/%2e%2e/42",
            "/api/course/course-cohorts/%2E%2E",
            "/api/course/course-cohorts%2f42",
            "/api/course/course-cohorts/4%2F2",
            "/api/course/course-cohorts/4%5C2",
            "/api/course/course-cohorts/4%002",
            "/api/course/course-cohorts/%252e%252e",
            "/api/course/course-cohorts/42/"})
    void a_path_that_needs_normalization_is_rejected_instead_of_fixed(String path) {
        assertThat(call(HttpMethod.GET, path, agent("agent.read agent.draft")).chained()).isFalse();
    }

    @Test
    void a_template_matches_exactly_one_segment() {
        assertThat(call(HttpMethod.GET, "/api/course/course-cohorts/42/extra", agent("agent.read")).chained())
                .isFalse();
        assertThat(call(HttpMethod.GET, "/api/course/course-cohorts/42", agent("agent.read")).chained())
                .isTrue();
    }

    @Test
    void matching_is_case_sensitive() {
        assertThat(call(HttpMethod.GET, "/api/Course/course-cohorts", agent("agent.read")).chained()).isFalse();
        assertThat(call(HttpMethod.GET, "/API/course/course-cohorts", agent("agent.read")).chained()).isFalse();
    }

    @Test
    void a_literal_entry_wins_over_a_template_and_its_scope_applies() {
        // authoring-parameters is declared with agent.draft, the template with agent.read.
        assertThat(call(HttpMethod.GET, "/api/engine-challenge/challenges/authoring-parameters",
                agent("agent.read")).status()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(call(HttpMethod.GET, "/api/engine-challenge/challenges/authoring-parameters",
                agent("agent.draft")).chained()).isTrue();
        assertThat(call(HttpMethod.GET, "/api/engine-challenge/challenges/7", agent("agent.read")).chained())
                .isTrue();
    }

    @Test
    void a_route_with_a_body_limit_requires_content_length_and_enforces_it() {
        String path = "/api/practical-challenge/evaluation-rubric/validate";

        assertThat(call(MockServerHttpRequest.post(path).header("Content-Length", "100").build(),
                agent("agent.read")).chained()).isTrue();
        Outcome tooBig = call(MockServerHttpRequest.post(path).header("Content-Length", "101").build(),
                agent("agent.read"));
        assertThat(tooBig.chained()).isFalse();
        assertThat(tooBig.status()).isEqualTo(HttpStatus.CONTENT_TOO_LARGE);
        Outcome chunked = call(MockServerHttpRequest.post(path).build(), agent("agent.read"));
        assertThat(chunked.chained()).isFalse();
        assertThat(chunked.status()).isEqualTo(HttpStatus.LENGTH_REQUIRED);
    }

    @Test
    void requests_without_a_token_or_with_another_principal_are_not_judged_here() {
        assertThat(call(HttpMethod.GET, "/api/roadmap/nodes", null).chained()).isTrue();
        Jwt user = Jwt.withTokenValue("t").header("alg", "RS256").subject("p").claim("type", "user").build();
        assertThat(call(HttpMethod.DELETE, "/api/users/me", user).chained()).isTrue();
        Jwt service = Jwt.withTokenValue("t").header("alg", "RS256").subject("s").claim("type", "service").build();
        assertThat(call(HttpMethod.POST, "/api/llm/internal/x", service).chained()).isTrue();
    }

    @Test
    void an_empty_allowlist_denies_every_agent_call() {
        AgentAllowlistFilter denyAll = new AgentAllowlistFilter(
                new AgentProperties(Duration.ofSeconds(2), Duration.ofSeconds(5), null),
                new ProblemWriter(Clock.systemUTC()));
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/course/course-cohorts"));
        exchange.getAttributes().put(PrivateRouteGuard.ATTR_JWT, agent("agent.read"));
        AtomicInteger chained = new AtomicInteger();

        denyAll.filter(exchange, e -> {
            chained.incrementAndGet();
            return Mono.empty();
        }).block();

        assertThat(chained).hasValue(0);
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }
}
