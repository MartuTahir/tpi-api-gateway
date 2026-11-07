package ar.edu.utn.frc.tup.p4.apigateway.web;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.support.NotFoundException;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.http.HttpMethod;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;

import java.net.ConnectException;
import java.net.UnknownHostException;
import java.util.concurrent.TimeoutException;

import static org.assertj.core.api.Assertions.assertThat;

class FallbackOutcomeTest {

    private static MockServerWebExchange exchange(MockServerHttpRequest.BaseBuilder<?> request, Throwable failure) {
        MockServerWebExchange ex = MockServerWebExchange.from(request);
        if (failure != null) {
            ex.getAttributes().put(ServerWebExchangeUtils.CIRCUITBREAKER_EXECUTION_EXCEPTION_ATTR, failure);
        }
        return ex;
    }

    @Test
    void a_read_never_has_an_unknown_outcome() {
        assertThat(FallbackController.outcomeUnknown(
                exchange(MockServerHttpRequest.get("/api/x"), new TimeoutException()))).isFalse();
        assertThat(FallbackController.outcomeUnknown(
                exchange(MockServerHttpRequest.method(HttpMethod.TRACE, "/api/x"),
                        new TimeoutException()))).isFalse();
    }

    @Test
    void a_write_that_timed_out_may_have_been_processed() {
        assertThat(FallbackController.outcomeUnknown(
                exchange(MockServerHttpRequest.post("/api/x"), new TimeoutException()))).isTrue();
    }

    @Test
    void a_write_with_no_recorded_failure_is_treated_as_unknown() {
        assertThat(FallbackController.outcomeUnknown(
                exchange(MockServerHttpRequest.put("/api/x"), null))).isTrue();
    }

    @Test
    void a_write_rejected_by_an_open_breaker_was_not_processed() {
        CircuitBreaker breaker = CircuitBreaker.ofDefaults("x");
        assertThat(FallbackController.outcomeUnknown(exchange(MockServerHttpRequest.post("/api/x"),
                CallNotPermittedException.createCallNotPermittedException(breaker)))).isFalse();
    }

    @Test
    void a_write_that_never_connected_was_not_processed() {
        assertThat(FallbackController.outcomeUnknown(exchange(MockServerHttpRequest.post("/api/x"),
                new RuntimeException("wrapped", new ConnectException("refused"))))).isFalse();
        assertThat(FallbackController.outcomeUnknown(exchange(MockServerHttpRequest.delete("/api/x"),
                new NotFoundException("no instance")))).isFalse();
        assertThat(FallbackController.outcomeUnknown(exchange(MockServerHttpRequest.post("/api/x"),
                new UnknownHostException("no such host")))).isFalse();
    }
}
