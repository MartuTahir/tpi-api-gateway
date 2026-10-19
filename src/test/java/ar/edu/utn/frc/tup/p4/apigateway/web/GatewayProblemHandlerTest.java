package ar.edu.utn.frc.tup.p4.apigateway.web;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ResponseStatusException;
import reactor.test.StepVerifier;

import java.time.Clock;

import static org.assertj.core.api.Assertions.assertThat;

class GatewayProblemHandlerTest {

    private final ProblemWriter writer = new ProblemWriter(Clock.systemUTC());

    private MockServerWebExchange exchange() {
        return MockServerWebExchange.from(MockServerHttpRequest.get("/api/whatever"));
    }

    private String bodyOf(MockServerWebExchange ex, ResponseStatusException rse) {
        StepVerifier.create(GatewayProblemHandler.handle(writer, ex, rse)).verifyComplete();
        return ex.getResponse().getBodyAsString().block();
    }

    @Test
    void code_404_maps_to_route_not_found() {
        var ex = exchange();
        String body = bodyOf(ex, new ResponseStatusException(HttpStatus.NOT_FOUND));

        assertThat(ex.getResponse().getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(body).contains("\"type\":\"https://tpi.utn.frc/errors/route-not-found\"")
                .contains("\"code\":\"ROUTE_NOT_FOUND\"");
    }

    @Test
    void code_405_maps_to_method_not_allowed() {
        var ex = exchange();
        String body = bodyOf(ex, new ResponseStatusException(HttpStatus.METHOD_NOT_ALLOWED));

        assertThat(ex.getResponse().getStatusCode()).isEqualTo(HttpStatus.METHOD_NOT_ALLOWED);
        assertThat(body).contains("\"type\":\"https://tpi.utn.frc/errors/method-not-allowed\"")
                .contains("\"code\":\"METHOD_NOT_ALLOWED\"");
    }

    @Test
    void code_403_maps_to_access_denied() {
        var ex = exchange();
        String body = bodyOf(ex, new ResponseStatusException(HttpStatus.FORBIDDEN));

        assertThat(ex.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(body).contains("\"type\":\"https://tpi.utn.frc/errors/access-denied\"")
                .contains("\"code\":\"FORBIDDEN\"");
    }

    @Test
    void another_status_goes_out_with_its_code_and_a_generic_type() {
        var ex = exchange();
        String body = bodyOf(ex, new ResponseStatusException(HttpStatus.BAD_REQUEST, "missing field xyz"));

        assertThat(ex.getResponse().getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(body).contains("\"status\":400")
                .contains("unexpected-error")
                .contains("\"code\":\"GATEWAY_REQUEST_REJECTED\"");
    }

    @Test
    void another_4xx_keeps_its_own_status_with_the_rejected_code() {
        var ex = exchange();
        String body = bodyOf(ex, new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE));

        assertThat(ex.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNSUPPORTED_MEDIA_TYPE);
        assertThat(body).contains("\"status\":415")
                .contains("\"type\":\"https://tpi.utn.frc/errors/unexpected-error\"")
                .contains("\"code\":\"GATEWAY_REQUEST_REJECTED\"");
    }

    @Test
    void an_unmapped_401_gets_the_shared_code_and_its_type() {
        var ex = exchange();
        String body = bodyOf(ex, new ResponseStatusException(HttpStatus.UNAUTHORIZED));

        assertThat(ex.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(body).contains("\"type\":\"https://tpi.utn.frc/errors/not-authenticated\"")
                .contains("\"code\":\"UNAUTHENTICATED\"");
    }

    @Test
    void an_unmapped_503_gets_the_shared_code_without_an_invented_retry_after() {
        var ex = exchange();
        String body = bodyOf(ex, new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE));

        assertThat(ex.getResponse().getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(ex.getResponse().getHeaders().getFirst("Retry-After")).isNull();
        assertThat(body).contains("\"type\":\"https://tpi.utn.frc/errors/service-unavailable\"")
                .contains("\"code\":\"SERVICE_UNAVAILABLE\"")
                .contains("\"params\":{}");
    }

    @Test
    void a_non_standard_status_keeps_its_value_and_gets_a_generic_title() {
        var ex = exchange();
        String body = bodyOf(ex, new ResponseStatusException(HttpStatusCode.valueOf(499)));

        assertThat(ex.getResponse().getStatusCode().value()).isEqualTo(499);
        assertThat(body).contains("\"status\":499")
                .contains("\"title\":\"Unexpected error\"")
                .contains("\"type\":\"https://tpi.utn.frc/errors/unexpected-error\"")
                .contains("\"code\":\"GATEWAY_REQUEST_REJECTED\"");
    }

    @Test
    void a_non_standard_5xx_keeps_its_value_as_an_internal_error() {
        var ex = exchange();
        String body = bodyOf(ex, new ResponseStatusException(HttpStatusCode.valueOf(520)));

        assertThat(ex.getResponse().getStatusCode().value()).isEqualTo(520);
        assertThat(body).contains("\"status\":520").contains("\"code\":\"INTERNAL_ERROR\"");
    }

    @Test
    void a_5xx_status_exception_is_an_internal_error() {
        var ex = exchange();
        String body = bodyOf(ex, new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT));

        assertThat(ex.getResponse().getStatusCode()).isEqualTo(HttpStatus.GATEWAY_TIMEOUT);
        assertThat(body).contains("\"status\":504")
                .contains("\"type\":\"https://tpi.utn.frc/errors/unexpected-error\"")
                .contains("\"code\":\"INTERNAL_ERROR\"");
    }

    @Test
    void a_status_that_is_not_an_error_goes_out_as_a_500() {
        // A 3xx without Location or a 2xx with an error body would confuse
        // clients and proxies: a rejection is always a 4xx or a 5xx.
        for (HttpStatus notAnError : new HttpStatus[] {HttpStatus.CONTINUE, HttpStatus.OK, HttpStatus.FOUND}) {
            var ex = exchange();
            String body = bodyOf(ex, new ResponseStatusException(notAnError));

            assertThat(ex.getResponse().getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
            assertThat(ex.getResponse().getHeaders().getFirst("Location")).isNull();
            assertThat(body).contains("\"status\":500")
                    .contains("\"type\":\"https://tpi.utn.frc/errors/unexpected-error\"")
                    .contains("\"code\":\"INTERNAL_ERROR\"");
        }
    }

    @Test
    void the_exception_message_is_NOT_copied_to_the_body() {
        // Sanitization: the reason can carry internal paths or request data.
        // The body carries fixed messages, nothing from the framework.
        var ex = exchange();
        String body = bodyOf(ex, new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "internal-secret-/etc/passwd-' OR '1'='1"));

        assertThat(body).doesNotContain("internal-secret")
                .doesNotContain("passwd")
                .contains("The request could not be processed.");
    }
}
