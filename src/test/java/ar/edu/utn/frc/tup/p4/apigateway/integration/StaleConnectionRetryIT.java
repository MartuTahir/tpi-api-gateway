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

import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The stale-connection retry measured through the real routing filters.
 *
 * <p>A unit test with a mocked chain cannot see this: NettyRoutingFilter marks
 * the exchange as already routed before it connects, and on a second pass it
 * skips routing altogether. A retry that does not reset the exchange never
 * reaches the upstream and answers an empty 200.
 */
class StaleConnectionRetryIT extends AbstractGatewayTest {

    private static final String PATH = "/api/users/public/ping";

    @Autowired
    CircuitBreakerRegistry circuitBreakerRegistry;

    private final AtomicInteger attempts = new AtomicInteger();

    @BeforeEach
    void resetBreakers() {
        circuitBreakerRegistry.getAllCircuitBreakers().forEach(CircuitBreaker::reset);
    }

    @AfterEach
    void restoreDestinationAndBreakers() {
        DESTINATION.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                return new MockResponse().setResponseCode(200).setBody("ok");
            }
        });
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
    }

    @Test
    void a_get_whose_retry_also_dies_is_a_503_not_an_empty_200() {
        destinationDropsTheFirst(Integer.MAX_VALUE);

        client.get().uri(PATH).exchange()
                .expectStatus().isEqualTo(503);

        assertThat(attempts).as("one original attempt and exactly one retry").hasValue(2);
    }
}
