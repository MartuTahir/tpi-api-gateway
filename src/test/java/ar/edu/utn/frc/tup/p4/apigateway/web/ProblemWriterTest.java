package ar.edu.utn.frc.tup.p4.apigateway.web;

import ar.edu.utn.frc.tup.p4.apigateway.constants.GatewayErrorCode;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.test.StepVerifier;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ProblemWriterTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** Fixed instant with sub-second precision, to prove the truncation. */
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-10-19T12:34:56.789Z"), ZoneOffset.UTC);

    private final ProblemWriter writer = new ProblemWriter(CLOCK);

    private static MockServerWebExchange exchange() {
        return MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/users/me").header("X-Request-Id", "req-1"));
    }

    private static Map<String, Object> body(MockServerWebExchange ex) throws Exception {
        String body = ex.getResponse().getBodyAsString().block();
        assertThat(body).as("written problem body").isNotNull();
        return MAPPER.readValue(body, new TypeReference<Map<String, Object>>() { });
    }

    @Test
    void the_body_carries_the_shared_contract() throws Exception {
        var ex = exchange();
        StepVerifier.create(writer.write(ex, GatewayErrorCode.USERS_SESSION_CLOSED,
                        "Session closed", "The session is no longer active."))
                .verifyComplete();

        assertThat(ex.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(ex.getResponse().getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(body(ex))
                .containsEntry("type", "https://tpi.utn.frc/errors/session-closed")
                .containsEntry("title", "Session closed")
                .containsEntry("status", 401)
                .containsEntry("detail", "The session is no longer active.")
                .containsEntry("instance", "/api/users/me")
                .containsEntry("request_id", "req-1")
                .containsEntry("code", "USERS_SESSION_CLOSED")
                .containsEntry("params", Map.of())
                .containsEntry("errors", List.of())
                .containsEntry("timestamp", "2026-10-19T12:34:56Z");
    }

    @Test
    void params_are_written_as_given() throws Exception {
        var ex = exchange();
        StepVerifier.create(writer.write(ex, GatewayErrorCode.USERS_PENDING_ACCOUNT,
                        "Account pending validation", "The account is not active.",
                        Map.of("accountStatus", "PENDING_COURSE")))
                .verifyComplete();

        assertThat(ex.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(body(ex)).containsEntry("params", Map.of("accountStatus", "PENDING_COURSE"));
    }

    @Test
    void null_params_are_written_as_empty() throws Exception {
        var ex = exchange();
        StepVerifier.create(writer.write(ex, GatewayErrorCode.UNAUTHENTICATED,
                        "Not authenticated", "No token.", null))
                .verifyComplete();

        assertThat(body(ex)).containsEntry("params", Map.of());
    }

    @Test
    void retry_after_sets_the_header_and_the_same_seconds_in_params() throws Exception {
        var ex = exchange();
        StepVerifier.create(writer.withRetryAfter(ex, GatewayErrorCode.GATEWAY_RATE_LIMITED,
                        "Too many attempts", "Try again later.", Duration.ofSeconds(42)))
                .verifyComplete();

        assertThat(ex.getResponse().getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(ex.getResponse().getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("42");
        assertThat(body(ex))
                .containsEntry("code", "GATEWAY_RATE_LIMITED")
                .containsEntry("params", Map.of("retryAfterSeconds", 42));
    }

    @Test
    void retry_after_is_rounded_up_to_whole_seconds_with_a_minimum_of_one() throws Exception {
        assertThat(retryAfterOf(Duration.ofMillis(400))).isEqualTo(1);
        assertThat(retryAfterOf(Duration.ofMillis(1500))).isEqualTo(2);
        assertThat(retryAfterOf(Duration.ofSeconds(5))).isEqualTo(5);
        assertThat(retryAfterOf(Duration.ZERO)).isEqualTo(1);
    }

    private long retryAfterOf(Duration wait) throws Exception {
        var ex = exchange();
        StepVerifier.create(writer.withRetryAfter(ex, GatewayErrorCode.SERVICE_UNAVAILABLE,
                        "Service unavailable", "Retry later.", wait))
                .verifyComplete();

        long header = Long.parseLong(ex.getResponse().getHeaders().getFirst(HttpHeaders.RETRY_AFTER));
        Object param = ((Map<?, ?>) body(ex).get("params")).get("retryAfterSeconds");
        assertThat(((Number) param).longValue()).as("params mirrors the header").isEqualTo(header);
        return header;
    }

    @Test
    void an_explicit_status_overrides_the_default_and_keeps_the_type() throws Exception {
        var ex = exchange();
        StepVerifier.create(writer.withStatus(ex, GatewayErrorCode.GATEWAY_REQUEST_REJECTED,
                        HttpStatus.CONFLICT, "Conflict", "The request could not be processed."))
                .verifyComplete();

        assertThat(ex.getResponse().getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(body(ex))
                .containsEntry("status", 409)
                .containsEntry("type", "https://tpi.utn.frc/errors/unexpected-error")
                .containsEntry("code", "GATEWAY_REQUEST_REJECTED");
    }

    @Test
    void extras_cannot_override_the_contract_keys() throws Exception {
        var ex = exchange();
        Map<String, Object> extras = new LinkedHashMap<>();
        extras.put("code", "HIJACKED");
        extras.put("params", Map.of("x", 1));
        extras.put("errors", List.of("x"));
        extras.put("timestamp", "yesterday");
        extras.put("type", "x");
        extras.put("status", 200);
        extras.put("title", "x");
        extras.put("detail", "x");
        extras.put("instance", "x");
        extras.put("request_id", "x");
        extras.put("extra_key", "kept");
        ex.getAttributes().put(ProblemWriter.ATTR_EXTRAS, extras);

        StepVerifier.create(writer.write(ex, GatewayErrorCode.UNAUTHENTICATED, "Not authenticated", "No token."))
                .verifyComplete();

        assertThat(body(ex))
                .containsEntry("code", "UNAUTHENTICATED")
                .containsEntry("params", Map.of())
                .containsEntry("errors", List.of())
                .containsEntry("timestamp", "2026-10-19T12:34:56Z")
                .containsEntry("type", "https://tpi.utn.frc/errors/not-authenticated")
                .containsEntry("status", 401)
                .containsEntry("title", "Not authenticated")
                .containsEntry("detail", "No token.")
                .containsEntry("instance", "/api/users/me")
                .containsEntry("request_id", "req-1")
                .containsEntry("extra_key", "kept");
    }

    @Test
    void the_extras_attribute_is_consumed_by_the_write() {
        var ex = exchange();
        ex.getAttributes().put(ProblemWriter.ATTR_EXTRAS, Map.of("account_status", "PENDING_COURSE"));

        StepVerifier.create(writer.write(ex, GatewayErrorCode.USERS_PENDING_ACCOUNT, "Pending", "Not active."))
                .verifyComplete();

        assertThat(ex.getAttributes()).doesNotContainKey(ProblemWriter.ATTR_EXTRAS);
    }

    @Test
    void the_exchange_extras_are_kept_at_the_root() throws Exception {
        var ex = exchange();
        ex.getAttributes().put(ProblemWriter.ATTR_EXTRAS, Map.of("account_status", "PENDING_COURSE"));

        StepVerifier.create(writer.write(ex, GatewayErrorCode.USERS_PENDING_ACCOUNT,
                        "Account pending validation", "The account is not active."))
                .verifyComplete();

        assertThat(body(ex)).containsEntry("account_status", "PENDING_COURSE");
    }

    @Test
    void no_request_id_header_means_no_request_id_member() throws Exception {
        var ex = MockServerWebExchange.from(MockServerHttpRequest.get("/api/users/me"));
        StepVerifier.create(writer.write(ex, GatewayErrorCode.UNAUTHENTICATED,
                        "Not authenticated", "No token."))
                .verifyComplete();

        assertThat(body(ex)).doesNotContainKey("request_id").containsEntry("code", "UNAUTHENTICATED");
    }

    @Test
    void a_committed_response_is_left_untouched() {
        var ex = exchange();
        StepVerifier.create(ex.getResponse().setComplete()).verifyComplete();

        StepVerifier.create(writer.withRetryAfter(ex, GatewayErrorCode.SERVICE_UNAVAILABLE,
                        "Service unavailable", "Retry later.", Duration.ofSeconds(5)))
                .verifyComplete();

        assertThat(ex.getResponse().getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isNull();
        assertThat(ex.getResponse().getStatusCode()).isNotEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    }
}
