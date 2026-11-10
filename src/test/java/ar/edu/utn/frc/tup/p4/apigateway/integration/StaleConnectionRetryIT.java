package ar.edu.utn.frc.tup.p4.apigateway.integration;

import ar.edu.utn.frc.tup.p4.apigateway.support.AbstractGatewayTest;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.RecordedRequest;
import okhttp3.mockwebserver.SocketPolicy;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The stale-connection retry measured through the real routing filters.
 *
 * <p>A unit test with a mocked chain cannot see this: NettyRoutingFilter marks
 * the exchange as already routed before it connects, and on a second pass it
 * skips routing altogether. A retry that does not reset the exchange never
 * reaches the upstream and answers an empty 200.
 *
 * <p>The exact attempt counts are intentional: the filter retries ONCE. They
 * hold because the destination only sees this gateway's requests (the base
 * drains it before each test and nothing else retries in front of it). If they
 * start failing, first check whether another retry layer or a probe now
 * reaches the destination, before suspecting the filter.
 */
class StaleConnectionRetryIT extends AbstractGatewayTest {

    private static final String PATH = "/api/users/public/ping";

    /** Breaker of the users route; the retry runs inside it. */
    private static final String BREAKER = "users-service";

    @Autowired
    CircuitBreakerRegistry circuitBreakerRegistry;

    private final AtomicInteger attempts = new AtomicInteger();

    @BeforeEach
    void resetBreakers() {
        circuitBreakerRegistry.getAllCircuitBreakers().forEach(CircuitBreaker::reset);
    }

    // The destination dispatcher needs no cleanup: the base class restores it
    // before every test. The breakers do, because the cached context shares them.
    @AfterEach
    void resetBreakersAfter() {
        circuitBreakerRegistry.getAllCircuitBreakers().forEach(CircuitBreaker::reset);
    }

    private void destinationDropsTheFirst(int dropped) {
        DESTINATION.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                if (attempts.incrementAndGet() <= dropped) {
                    return new MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST);
                }
                return new MockResponse().setResponseCode(200).setBody("recovered");
            }
        });
    }

    @Test
    void a_get_whose_connection_dies_is_sent_again_and_returns_the_upstream_response() {
        destinationDropsTheFirst(1);

        client.get().uri(PATH).exchange()
                .expectStatus().isOk()
                .expectBody(String.class).isEqualTo("recovered");

        assertThat(attempts).as("the retry reached the upstream a second time").hasValue(2);
        CircuitBreaker.Metrics metrics = circuitBreakerRegistry.circuitBreaker(BREAKER).getMetrics();
        assertThat(metrics.getNumberOfSuccessfulCalls()).as("a recovered request is one success").isEqualTo(1);
        assertThat(metrics.getNumberOfFailedCalls()).as("the dropped attempt is not a failure").isZero();
    }

    @Test
    void the_retry_sends_the_same_headers_without_duplicating_them() throws InterruptedException {
        destinationDropsTheFirst(1);

        client.get().uri(PATH).exchange().expectStatus().isOk();

        RecordedRequest first = lastRequestToDestination();
        RecordedRequest retried = lastRequestToDestination();
        Map<String, List<String>> sent = first.getHeaders().toMultimap();
        assertThat(retried.getHeaders().toMultimap())
                .as("the retry re-runs the same exchange, it does not rebuild it")
                .isEqualTo(sent);
        assertThat(sent).as("filters that ran twice must not add a header twice")
                .allSatisfy((name, values) -> assertThat(values).as(name).hasSize(1));
    }

    @Test
    void a_get_whose_retry_also_dies_is_a_503_not_an_empty_200() {
        destinationDropsTheFirst(Integer.MAX_VALUE);

        client.get().uri(PATH).exchange()
                .expectStatus().isEqualTo(503);

        assertThat(attempts).as("one original attempt and exactly one retry").hasValue(2);
        assertThat(circuitBreakerRegistry.circuitBreaker(BREAKER).getMetrics().getNumberOfFailedCalls())
                .as("the breaker counts the request once, as a failure")
                .isEqualTo(1);
    }
}
