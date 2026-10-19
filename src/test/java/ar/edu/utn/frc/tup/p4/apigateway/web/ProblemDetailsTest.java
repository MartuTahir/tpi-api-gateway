package ar.edu.utn.frc.tup.p4.apigateway.web;

import ar.edu.utn.frc.tup.p4.apigateway.constants.ErrorTypes;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.test.StepVerifier;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The deprecated static adapter: its signatures are unchanged for the callers
 * on other branches, and it still produces the full contract with a code
 * deduced from the type and status.
 */
@SuppressWarnings("deprecation")
class ProblemDetailsTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static Map<String, Object> bodyOf(MockServerWebExchange ex) throws Exception {
        return MAPPER.readValue(ex.getResponse().getBodyAsString().block(),
                new TypeReference<Map<String, Object>>() { });
    }

    private MockServerWebExchange exchange() {
        return MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/users/me").header("X-Request-Id", "req-1"));
    }

    @Test
    void writes_a_ProblemDetail_with_RFC_9457_content_type() {
        var ex = exchange();
        StepVerifier.create(ProblemDetails.write(ex, HttpStatus.UNAUTHORIZED,
                        ErrorTypes.SESSION_CLOSED, "Session closed",
                        "The session is no longer active."))
                .verifyComplete();

        assertThat(ex.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(ex.getResponse().getHeaders().getContentType())
                .hasToString("application/problem+json");
    }

    @Test
    void code_429_carries_Retry_After_and_the_type_shared_with_users_service() {
        // DEC-24: the frontend has ONE handling branch and does not need to
        // know whether the Gateway or auth/ answered.
        var ex = exchange();
        StepVerifier.create(ProblemDetails.withRetryAfter(ex, HttpStatus.TOO_MANY_REQUESTS,
                        ErrorTypes.TOO_MANY_ATTEMPTS, "Too many attempts",
                        "You exceeded the limit.", Duration.ofSeconds(60)))
                .verifyComplete();

        assertThat(ex.getResponse().getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("60");
        assertThat(ErrorTypes.TOO_MANY_ATTEMPTS.toString()).endsWith("/too-many-attempts");
    }

    @Test
    void code_503_for_a_down_Redis_carries_Retry_After() {
        // DEC-01: fail-closed, but the client has to know that retrying helps
        // — unlike the 401, where retrying fixes nothing.
        var ex = exchange();
        StepVerifier.create(ProblemDetails.withRetryAfter(ex, HttpStatus.SERVICE_UNAVAILABLE,
                        ErrorTypes.SERVICE_UNAVAILABLE, "Unavailable",
                        "Retry in a few seconds.", Duration.ofSeconds(5)))
                .verifyComplete();

        assertThat(ex.getResponse().getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(ex.getResponse().getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("5");
    }

    @Test
    void the_extra_exchange_keys_end_up_in_the_body() {
        // AccountStateGuard adds account_status, which is what the frontend uses
        // to decide which screen to send the person to.
        var ex = exchange();
        ex.getAttributes().put(ProblemWriter.ATTR_EXTRAS,
                Map.of("account_status", "PENDING_COURSE"));

        StepVerifier.create(ProblemDetails.write(ex, HttpStatus.FORBIDDEN,
                        ErrorTypes.PENDING_ACCOUNT, "Account pending", "It is not active."))
                .verifyComplete();

        String body = ex.getResponse().getBodyAsString().block();
        assertThat(body).contains("\"account_status\":\"PENDING_COURSE\"");
    }

    @Test
    void the_body_carries_the_request_id_so_the_user_can_report_it() {
        var ex = exchange();
        StepVerifier.create(ProblemDetails.write(ex, HttpStatus.UNAUTHORIZED,
                        ErrorTypes.NOT_AUTHENTICATED, "Not authenticated", "No token."))
                .verifyComplete();

        assertThat(ex.getResponse().getBodyAsString().block())
                .contains("\"request_id\":\"req-1\"")
                .doesNotContain("requestId")
                .contains("\"instance\":\"/api/users/me\"");
    }

    @Test
    void the_old_signature_writes_the_full_contract_with_a_deduced_code() throws Exception {
        var ex = exchange();
        Instant before = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        StepVerifier.create(ProblemDetails.write(ex, HttpStatus.UNAUTHORIZED,
                        ErrorTypes.SESSION_CLOSED, "Session closed", "The session is no longer active."))
                .verifyComplete();

        Map<String, Object> body = bodyOf(ex);
        assertThat(body)
                .containsEntry("type", "https://tpi.utn.frc/errors/session-closed")
                .containsEntry("status", 401)
                .containsEntry("code", "USERS_SESSION_CLOSED")
                .containsEntry("params", Map.of())
                .containsEntry("errors", List.of());
        // The static path has no injected Clock: it falls back to UTC now.
        Instant timestamp = Instant.parse((String) body.get("timestamp"));
        assertThat(timestamp).isBetween(before, Instant.now());
        assertThat((String) body.get("timestamp")).endsWith("Z").doesNotContain(".");
    }

    @Test
    void the_old_retry_signature_adds_retryAfterSeconds_to_params() throws Exception {
        var ex = exchange();
        StepVerifier.create(ProblemDetails.withRetryAfter(ex, HttpStatus.SERVICE_UNAVAILABLE,
                        ErrorTypes.SERVICE_UNAVAILABLE, "Unavailable", "Retry.", Duration.ofSeconds(7)))
                .verifyComplete();

        assertThat(bodyOf(ex))
                .containsEntry("code", "SERVICE_UNAVAILABLE")
                .containsEntry("params", Map.of("retryAfterSeconds", 7));
    }

    @Test
    void the_old_retry_signature_rounds_a_sub_second_wait_up_to_one() throws Exception {
        var ex = exchange();
        StepVerifier.create(ProblemDetails.withRetryAfter(ex, HttpStatus.SERVICE_UNAVAILABLE,
                        ErrorTypes.SERVICE_UNAVAILABLE, "Unavailable", "Retry.", Duration.ofMillis(400)))
                .verifyComplete();

        assertThat(ex.getResponse().getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("1");
        assertThat(bodyOf(ex)).containsEntry("params", Map.of("retryAfterSeconds", 1));
    }

    @Test
    void an_account_status_extra_is_mirrored_as_params_accountStatus() throws Exception {
        var ex = exchange();
        ex.getAttributes().put(ProblemWriter.ATTR_EXTRAS, Map.of("account_status", "PENDING_COURSE"));
        StepVerifier.create(ProblemDetails.write(ex, HttpStatus.FORBIDDEN,
                        ErrorTypes.PENDING_ACCOUNT, "Account pending", "It is not active."))
                .verifyComplete();

        assertThat(bodyOf(ex))
                .containsEntry("code", "USERS_PENDING_ACCOUNT")
                .containsEntry("account_status", "PENDING_COURSE")
                .containsEntry("params", Map.of("accountStatus", "PENDING_COURSE"));
    }

    @Test
    void the_deprecated_alias_is_the_same_attribute_as_the_writer_one() {
        // A guard on another branch may still put its extras under the old name.
        assertThat(ProblemDetails.ATTR_EXTRAS).isEqualTo(ProblemWriter.ATTR_EXTRAS);
    }

    @Test
    void the_types_the_open_branches_use_map_to_their_codes() throws Exception {
        // The guards on feature/integration-m10-fixes, integration-org-gateway and
        // org-gateway-foundation (OrganizationServiceGuard, InternalAuthzRouteGuard)
        // still call the deprecated static methods with these five existing
        // type/status pairs. Pin that they keep mapping to the shared codes.
        var routeNotFound = exchange();
        StepVerifier.create(ProblemDetails.write(routeNotFound, HttpStatus.NOT_FOUND,
                ErrorTypes.ROUTE_NOT_FOUND, "Route not found", "No route.")).verifyComplete();
        assertThat(bodyOf(routeNotFound)).containsEntry("code", "ROUTE_NOT_FOUND");

        var sessionClosed = exchange();
        StepVerifier.create(ProblemDetails.write(sessionClosed, HttpStatus.UNAUTHORIZED,
                ErrorTypes.SESSION_CLOSED, "Session closed", "Closed.")).verifyComplete();
        assertThat(bodyOf(sessionClosed)).containsEntry("code", "USERS_SESSION_CLOSED");

        var unavailable = exchange();
        StepVerifier.create(ProblemDetails.withRetryAfter(unavailable, HttpStatus.SERVICE_UNAVAILABLE,
                ErrorTypes.SERVICE_UNAVAILABLE, "Unavailable", "Retry.", Duration.ofSeconds(5)))
                .verifyComplete();
        assertThat(unavailable.getResponse().getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("5");
        assertThat(bodyOf(unavailable))
                .containsEntry("code", "SERVICE_UNAVAILABLE")
                .containsEntry("params", Map.of("retryAfterSeconds", 5));

        var notAuthenticated = exchange();
        StepVerifier.create(ProblemDetails.write(notAuthenticated, HttpStatus.UNAUTHORIZED,
                ErrorTypes.NOT_AUTHENTICATED, "Not authenticated", "No token.")).verifyComplete();
        assertThat(bodyOf(notAuthenticated)).containsEntry("code", "UNAUTHENTICATED");

        var accessDenied = exchange();
        StepVerifier.create(ProblemDetails.write(accessDenied, HttpStatus.FORBIDDEN,
                ErrorTypes.ACCESS_DENIED, "Access denied", "Denied.")).verifyComplete();
        assertThat(bodyOf(accessDenied)).containsEntry("code", "FORBIDDEN");
    }

    @Test
    void an_unknown_type_keeps_its_type_and_gets_a_status_based_code() throws Exception {
        // An unmigrated guard on another branch may use a type this enum does
        // not know yet: its `type` must go out unchanged.
        URI unknown = URI.create("https://tpi.utn.frc/errors/organization-unavailable");
        var ex = exchange();
        StepVerifier.create(ProblemDetails.withRetryAfter(ex, HttpStatus.SERVICE_UNAVAILABLE,
                        unknown, "Unavailable", "Retry.", Duration.ofSeconds(3)))
                .verifyComplete();

        assertThat(bodyOf(ex))
                .containsEntry("type", unknown.toString())
                .containsEntry("code", "SERVICE_UNAVAILABLE");
    }
}
