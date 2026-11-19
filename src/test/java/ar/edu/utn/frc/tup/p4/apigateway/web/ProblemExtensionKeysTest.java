package ar.edu.utn.frc.tup.p4.apigateway.web;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.AccountGateProperties;
import ar.edu.utn.frc.tup.p4.apigateway.config.properties.ResilienceProperties;
import ar.edu.utn.frc.tup.p4.apigateway.constants.GatewayErrorCode;
import ar.edu.utn.frc.tup.p4.apigateway.filters.AccountStateGuard;
import ar.edu.utn.frc.tup.p4.apigateway.filters.PrivateRouteGuard;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.security.oauth2.jwt.Jwt;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Guards the wire naming of the problem+json bodies the gateway builds itself:
 * the RFC 9457 members are single words, and every extension member is
 * snake_case (`request_id`, `account_status`), the same convention
 * users-service follows. Internal names (Java fields, MDC/log keys, header
 * names) stay camelCase; only the wire keys change.
 *
 * <p>The bodies are hand-built maps, so the record scanner used elsewhere
 * cannot see them. Every gateway key producer is exercised here:
 * {@link ProblemWriter} (base members plus {@code request_id}, {@code code},
 * {@code params}, {@code errors}, {@code timestamp} and
 * {@code params.retryAfterSeconds}) and {@link AccountStateGuard}
 * ({@code account_status} at the root, {@code accountStatus} in params).
 * Keys INSIDE {@code params} are camelCase, as users-service writes them
 * (ApiException#with mirrors each snake_case root extra into params with
 * toCamelCase). {@link FallbackController} adds
 * {@code params.outcomeUnknown} to the breaker fallback and is exercised
 * below; the other rejection paths ({@code GatewayErrorHandler},
 * {@code GatewayProblemHandler}, {@code PrivateRouteGuard},
 * {@code RateLimitFilter}, {@code SecurityProblemHandlers},
 * {@code ServiceAudienceFilter}, {@code SessionGuard}, {@code BulkheadFilter})
 * add no keys of their own: they all go through {@code ProblemWriter}.
 */
class ProblemExtensionKeysTest {

    /** Wire key pattern: lower-case words joined by single underscores. */
    private static final Pattern SNAKE_CASE_KEY =
            Pattern.compile("^[a-z][a-z0-9]*(_[a-z0-9]+)*$");

    /** Params key pattern: lower camelCase, the users-service convention. */
    private static final Pattern CAMEL_CASE_KEY = Pattern.compile("^[a-z][a-z0-9]*([A-Z][a-z0-9]*)*$");

    /** Jackson mapper for reading the written body back as a map. */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** A rejecting guard never calls the chain: reaching it fails the test. */
    private static final GatewayFilterChain UNREACHABLE_CHAIN =
            exchange -> Mono.error(new AssertionError("a rejecting guard must not call the chain"));

    @Test
    void problem_details_writes_only_snake_case_keys() throws Exception {
        var exchange = problemExchange("/api/users/me");

        StepVerifier.create(new ProblemWriter(Clock.systemUTC()).withRetryAfter(exchange,
                        GatewayErrorCode.SERVICE_UNAVAILABLE, "Unavailable", "Retry.", Duration.ofSeconds(5)))
                .verifyComplete();

        Map<String, Object> body = readBody(exchange);
        assertThat(body.keySet()).containsExactlyInAnyOrder(
                "type", "title", "status", "detail", "instance", "request_id",
                "code", "params", "errors", "timestamp");
        assertSnakeCaseKeys(body);
        assertThat(params(body)).containsOnlyKeys("retryAfterSeconds");
        assertCamelCaseKeys(params(body));
    }

    @Test
    void account_state_guard_adds_its_extension_in_snake_case() throws Exception {
        var guard = new AccountStateGuard(
                new AccountGateProperties(List.of("/api/users/**")), new ProblemWriter(Clock.systemUTC()));
        var exchange = problemExchange("/api/cursos/mis-cursos");
        exchange.getAttributes().put(PrivateRouteGuard.ATTR_JWT, pendingAccountJwt());

        StepVerifier.create(guard.filter(exchange, UNREACHABLE_CHAIN)).verifyComplete();

        Map<String, Object> body = readBody(exchange);
        assertThat(body)
                .containsEntry("account_status", "PENDING_COURSE")
                .containsEntry("request_id", "req-1");
        assertThat(params(body)).containsOnlyKeys("accountStatus")
                .containsEntry("accountStatus", "PENDING_COURSE");
        assertThat(body).doesNotContainKeys("accountStatus", "requestId");
        assertSnakeCaseKeys(body);
        assertCamelCaseKeys(params(body));
    }

    @Test
    void the_breaker_fallback_adds_the_write_outcome_in_camel_case() throws Exception {
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.post("/api/users/me"));
        exchange.getAttributes().put(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR,
                Route.async().id("allowlist-users-service").uri("lb://users-service")
                        .predicate(request -> true).build());

        StepVerifier.create(new FallbackController(fallbackResilience(), new ProblemWriter(Clock.systemUTC()))
                        .fallback("servicio", exchange))
                .verifyComplete();

        Map<String, Object> body = readBody(exchange);
        assertThat(params(body))
                .containsOnlyKeys("outcomeUnknown", "retryAfterSeconds")
                .containsEntry("outcomeUnknown", true);
        assertCamelCaseKeys(params(body));
    }

    private static ResilienceProperties fallbackResilience() {
        return new ResilienceProperties(20, 50, Duration.ofSeconds(10), 3,
                Duration.ofSeconds(3), Duration.ofSeconds(30), Duration.ofHours(1), false,
                Duration.ofSeconds(5), Duration.ofSeconds(10));
    }

    private static Jwt pendingAccountJwt() {
        return Jwt.withTokenValue("token")
                .header("alg", "none")
                .subject("person-1")
                .claim("type", "user")
                .claim("est", "PENDING_COURSE")
                .claim("pwd", false)
                .claim("onb", false)
                .build();
    }

    private static MockServerWebExchange problemExchange(String path) {
        return MockServerWebExchange.from(
                MockServerHttpRequest.get(path).header("X-Request-Id", "req-1"));
    }

    private static Map<String, Object> readBody(MockServerWebExchange exchange) throws Exception {
        String body = exchange.getResponse().getBodyAsString().block();
        assertThat(body).as("written problem body").isNotNull();
        return MAPPER.readValue(body, new TypeReference<Map<String, Object>>() { });
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> params(Map<String, Object> body) {
        assertThat(body.get("params")).as("params member").isInstanceOf(Map.class);
        return (Map<String, Object>) body.get("params");
    }

    private static void assertCamelCaseKeys(Map<String, Object> params) {
        assertThat(params.keySet()).allSatisfy(key ->
                assertThat(CAMEL_CASE_KEY.matcher(key).matches())
                        .as("params key '%s' is not camelCase", key)
                        .isTrue());
    }

    private static void assertSnakeCaseKeys(Map<String, Object> body) {
        assertThat(body.keySet()).allSatisfy(key ->
                assertThat(SNAKE_CASE_KEY.matcher(key).matches())
                        .as("problem body key '%s' is not snake_case", key)
                        .isTrue());
    }
}
