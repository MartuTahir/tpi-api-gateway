package ar.edu.utn.frc.tup.p4.apigateway.integration;

import ar.edu.utn.frc.tup.p4.apigateway.loadbalancer.ServedByHeaderFilter;
import ar.edu.utn.frc.tup.p4.apigateway.support.VariantGatewayTest;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.RecordedRequest;
import okhttp3.mockwebserver.SocketPolicy;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.util.concurrent.TimeUnit;

import static ar.edu.utn.frc.tup.p4.apigateway.loadbalancer.VariantServiceInstanceListSupplier.VARIANT_HEADER;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * W2 P1: with the flag on, a broken variant must NOT contaminate the stable
 * traffic. The route lanes give each lane its own circuit breaker, so the
 * variant lane can open while the stable lane keeps answering.
 *
 * <p>
 * The accepted trade-off of the lane design, measured here: the variant lane
 * breaker is shared by EVERY variant of the service (not per hint), so a
 * broken variant opens the lane for the other developers' variants too. It
 * never affects the stable traffic.
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class VariantCircuitBreakerIT extends VariantGatewayTest {

    // The breaker evaluates after min(minimumNumberOfCalls=100, window=20) = 20
    // calls. Every GET is retried once, so each request is 2 breaker calls and
    // 20 requests are enough to fill the window twice over.
    private static final int FILL_REQUESTS = 20;

    @Autowired
    CircuitBreakerRegistry circuitBreakerRegistry;

    @DynamicPropertySource
    static void variantsEnabled(DynamicPropertyRegistry r) {
        r.add("gateway.variants.enabled", () -> "true");
    }

    @BeforeEach
    void resetBreakers() {
        circuitBreakerRegistry.getAllCircuitBreakers().forEach(CircuitBreaker::reset);
    }

    @AfterEach
    void resetBreakersAfter() {
        circuitBreakerRegistry.getAllCircuitBreakers().forEach(CircuitBreaker::reset);
    }

    private WebTestClient.ResponseSpec ping(String... hintValues) {
        WebTestClient.RequestHeadersSpec<?> spec = client.get().uri("/api/users/public/ping");
        for (String hint : hintValues) {
            spec = spec.header(VARIANT_HEADER, hint);
        }
        return spec.exchange();
    }

    private void fillTheVariantLaneWithFailures() {
        BROKEN.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                return new MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST);
            }
        });
        for (int i = 0; i < FILL_REQUESTS; i++) {
            ping("broken").expectStatus().isEqualTo(503);
        }
    }

    @Test
    @Order(1)
    void p1_A_BROKEN_variant_opens_ONLY_its_lane_and_the_stable_traffic_keeps_flowing() {
        fillTheVariantLaneWithFailures();

        assertThat(circuitBreakerRegistry.circuitBreaker("users-service.variant").getState())
                .as("the variant lane breaker is open after the failures")
                .isEqualTo(CircuitBreaker.State.OPEN);

        int stable = DESTINATION.getRequestCount();
        ping().expectStatus().isOk()
                .expectHeader().doesNotExist(ServedByHeaderFilter.SERVED_BY_HEADER);
        assertThat(DESTINATION.getRequestCount()).as("the stable instance answered").isGreaterThan(stable);

        assertThat(circuitBreakerRegistry.circuitBreaker("users-service").getState())
                .as("the stable lane breaker never saw the variant failures")
                .isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    @Order(2)
    void the_variant_lane_breaker_is_shared_by_EVERY_variant_of_the_service() {
        fillTheVariantLaneWithFailures();

        // Another developer's variant and an allowlisted hint nobody declares both run on the
        // shared variant lane, so they get the open breaker too: that is the
        // documented trade-off of one lane per service.
        ping("ramiro").expectStatus().isEqualTo(503);
        ping("nobody").expectStatus().isEqualTo(503);
        // A hint that is not allowlisted never entered the lane: it is plain stable traffic.
        ping("ghost").expectStatus().isOk();

        // The stable lane, the one that carries production traffic, is intact.
        int stable = DESTINATION.getRequestCount();
        ping().expectStatus().isOk()
                .expectHeader().doesNotExist(ServedByHeaderFilter.SERVED_BY_HEADER);
        assertThat(DESTINATION.getRequestCount()).as("the stable instance answered").isGreaterThan(stable);
    }

    @Test
    @Order(3)
    void an_allowlisted_hint_that_matches_NOTHING_uses_the_variant_lane() {
        // No need to fill anything: the unmatched hint is served by the stable
        // instance through the variant lane, so it still succeeds.
        ping("nobody").expectStatus().isOk()
                .expectHeader().valueEquals(ServedByHeaderFilter.SERVED_BY_HEADER, "users-stable");
    }

    @Test
    @Order(4)
    void a_variant_answering_500_does_not_open_the_lane_and_the_status_reaches_the_caller() {
        BROKEN.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                return new MockResponse().setResponseCode(500);
            }
        });
        // A preceding timeout test can complete its cancellation asynchronously.
        circuitBreakerRegistry.circuitBreaker("users-service.variant").reset();
        for (int i = 0; i < FILL_REQUESTS; i++) {
            ping("broken").expectStatus().isEqualTo(500);
        }

        assertThat(circuitBreakerRegistry.circuitBreaker("users-service.variant").getState())
                .as("a plain 5xx from a variant is a debugging signal, not a lane failure")
                .isEqualTo(CircuitBreaker.State.CLOSED);
    }

    // Keep this last because the delayed MockWebServer response may outlive the gateway timeout.
    @Test
    @Order(5)
    void the_variant_lane_has_its_own_default_deadline() {
        BROKEN.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                return new MockResponse().setResponseCode(200).setBody("slow")
                        .setHeadersDelay(4, TimeUnit.SECONDS);
            }
        });

        // Variant routes now carry their own route-local 3 s deadline, even
        // though their breaker retains its separate 28 s TimeLimiter setting.
        ping("broken").expectStatus().isEqualTo(503)
                .expectHeader().contentType("application/problem+json")
                .expectBody().jsonPath("$.type").value(value ->
                        assertThat((String) value).endsWith("/service-unavailable"));
        assertThat(circuitBreakerRegistry.circuitBreaker("users-service.variant").getMetrics()
                .getNumberOfFailedCalls()).isGreaterThan(0);
    }

}
