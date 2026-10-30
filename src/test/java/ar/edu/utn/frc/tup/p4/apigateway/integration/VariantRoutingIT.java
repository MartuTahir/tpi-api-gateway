package ar.edu.utn.frc.tup.p4.apigateway.integration;

import ar.edu.utn.frc.tup.p4.apigateway.constants.IdentityHeaders;
import ar.edu.utn.frc.tup.p4.apigateway.loadbalancer.ServedByHeaderFilter;
import ar.edu.utn.frc.tup.p4.apigateway.support.TokenFactory;
import ar.edu.utn.frc.tup.p4.apigateway.support.VariantGatewayTest;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static ar.edu.utn.frc.tup.p4.apigateway.loadbalancer.VariantServiceInstanceListSupplier.VARIANT_HEADER;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * W2 rules 1 to 6 plus P2 (retry keeps the hint) and P4 (the pipeline forwards
 * {@code X-Tpi-Variant}) and P3 (the bulkhead separates the lanes), with
 * {@code gateway.variants.enabled=true}.
 */
class VariantRoutingIT extends VariantGatewayTest {

    @Autowired
    CircuitBreakerRegistry circuitBreakerRegistry;

    @Autowired
    ReactiveStringRedisTemplate redis;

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

    // -----------------------------------------------------------------------
    // Rules 1 to 5
    // -----------------------------------------------------------------------

    @Test
    void rule3_a_request_WITHOUT_the_header_is_served_only_by_a_stable_instance() {
        int a = RAMIRO_A.getRequestCount();
        int b = RAMIRO_B.getRequestCount();
        int qa = QA.getRequestCount();
        int broken = BROKEN.getRequestCount();

        ping().expectStatus().isOk()
                .expectHeader().doesNotExist(ServedByHeaderFilter.SERVED_BY_HEADER);

        assertThat(RAMIRO_A.getRequestCount()).isEqualTo(a);
        assertThat(RAMIRO_B.getRequestCount()).isEqualTo(b);
        assertThat(QA.getRequestCount()).isEqualTo(qa);
        assertThat(BROKEN.getRequestCount()).isEqualTo(broken);
    }

    @Test
    void rule2_an_allowlisted_hint_that_no_instance_declares_falls_back_to_the_stable_instances() throws Exception {
        ping("nobody").expectStatus().isOk()
                .expectHeader().valueEquals(ServedByHeaderFilter.SERVED_BY_HEADER, "users-stable");
        assertThat(requestTo(DESTINATION).getPath()).isEqualTo("/api/users/public/ping");
    }

    @Test
    void a_hint_that_is_not_allowlisted_is_plain_stable_traffic_without_a_served_by_header() throws Exception {
        ping("ghost").expectStatus().isOk()
                .expectHeader().doesNotExist(ServedByHeaderFilter.SERVED_BY_HEADER);
        assertThat(requestTo(DESTINATION).getPath()).isEqualTo("/api/users/public/ping");
    }

    @Test
    void rule1_the_FIRST_matching_hint_wins() {
        // martina is declared by the qa instance, ramiro by the two ramiro
        // instances; in both orders only the first hint is considered.
        ping("martina,ramiro").expectStatus().isOk()
                .expectHeader().valueEquals(ServedByHeaderFilter.SERVED_BY_HEADER, "users-qa");
        ping("ramiro,martina").expectStatus().isOk()
                .expectHeader().valueMatches(ServedByHeaderFilter.SERVED_BY_HEADER, "users-ramiro-[ab]");
    }

    @Test
    void rule4_an_instance_with_several_hints_matches_any_of_them() {
        ping("qa").expectStatus().isOk()
                .expectHeader().valueEquals(ServedByHeaderFilter.SERVED_BY_HEADER, "users-qa");
        ping("martina").expectStatus().isOk()
                .expectHeader().valueEquals(ServedByHeaderFilter.SERVED_BY_HEADER, "users-qa");
    }

    @Test
    void rule5_a_service_with_only_variants_and_no_match_answers_503() {
        // cursos-service has a single instance with hint "solo" and no stable
        // sibling: no header and an unmatched hint must both be refused instead
        // of leaking the variant.
        client.get().uri("/api/cursos/public/ping")
                .exchange().expectStatus().isEqualTo(503)
                .expectHeader().doesNotExist(ServedByHeaderFilter.SERVED_BY_HEADER);
        client.get().uri("/api/cursos/public/ping").header(VARIANT_HEADER, "ghost")
                .exchange().expectStatus().isEqualTo(503)
                .expectHeader().doesNotExist(ServedByHeaderFilter.SERVED_BY_HEADER);
        client.get().uri("/api/cursos/public/ping").header(VARIANT_HEADER, "solo")
                .exchange().expectStatus().isOk()
                .expectHeader().valueEquals(ServedByHeaderFilter.SERVED_BY_HEADER, "users-cursos");
    }

    @Test
    void rule6_served_by_reports_the_instance_of_the_hop() {
        ping().expectStatus().isOk()
                .expectHeader().doesNotExist(ServedByHeaderFilter.SERVED_BY_HEADER);
        ping("ramiro").expectStatus().isOk()
                .expectHeader().valueMatches(ServedByHeaderFilter.SERVED_BY_HEADER, "users-ramiro-[ab]");
    }

    @Test
    void a_request_without_a_hint_gets_no_served_by_header() {
        ping().expectStatus().isOk().expectHeader().doesNotExist(ServedByHeaderFilter.SERVED_BY_HEADER);
    }

    @Test
    void rule2_through_the_variant_lane_an_unmatched_hint_is_served_by_a_stable_instance() {
        // Same observable as rule 2: an allowlisted hint that matches no
        // instance ends on a stable instance. VariantCircuitBreakerIT proves it
        // entered through the variant lane.
        ping("nobody").expectStatus().isOk()
                .expectHeader().valueEquals(ServedByHeaderFilter.SERVED_BY_HEADER, "users-stable");
    }

    // -----------------------------------------------------------------------
    // P2 - retry keeps the hint
    // -----------------------------------------------------------------------

    @Test
    void p2_a_RETRY_stays_inside_the_hint_pool_and_never_reaches_a_foreign_instance() throws Exception {
        // 501 is a 5xx the route breaker does NOT convert (its statusCodes are
        // 500,502,503,504), so the Retry filter really re-issues. The first
        // attempt across the two ramiro instances answers 501, the retry 200
        // (one shared counter, so the order does not matter): the same hint must
        // be replayed against the sibling ramiro instance, never against the
        // stable instance or another variant.
        Dispatcher sharedAttempts = failOnceDispatcher(501);
        RAMIRO_A.setDispatcher(sharedAttempts);
        RAMIRO_B.setDispatcher(sharedAttempts);

        int stable = DESTINATION.getRequestCount();
        int qa = QA.getRequestCount();
        int broken = BROKEN.getRequestCount();

        ping("ramiro").expectStatus().isOk()
                .expectHeader().valueMatches(ServedByHeaderFilter.SERVED_BY_HEADER, "users-ramiro-[ab]");

        RecordedRequest first = requestTo(RAMIRO_A);
        RecordedRequest second = requestTo(RAMIRO_B);
        assertThat(first.getHeader(VARIANT_HEADER)).isEqualTo("ramiro");
        assertThat(second.getHeader(VARIANT_HEADER)).isEqualTo("ramiro");
        assertThat(first.getPath()).isEqualTo("/api/users/public/ping");
        assertThat(second.getPath()).isEqualTo("/api/users/public/ping");

        assertThat(DESTINATION.getRequestCount()).isEqualTo(stable);
        assertThat(QA.getRequestCount()).isEqualTo(qa);
        assertThat(BROKEN.getRequestCount()).isEqualTo(broken);
    }

    @Test
    void p2_on_the_variant_lane_a_5xx_is_retried_inside_the_hint_pool() {
        // The lane breaker does not convert status codes, so nothing commits the
        // response before the Retry filter runs: the GET is retried once, and the
        // retry goes through the supplier again with the same hint.
        Dispatcher sharedAttempts = failOnceDispatcher(500);
        RAMIRO_A.setDispatcher(sharedAttempts);
        RAMIRO_B.setDispatcher(sharedAttempts);

        int ramiroA = RAMIRO_A.getRequestCount();
        int ramiroB = RAMIRO_B.getRequestCount();

        ping("ramiro").expectStatus().isOk();

        assertThat(RAMIRO_A.getRequestCount() - ramiroA + RAMIRO_B.getRequestCount() - ramiroB)
                .as("two attempts, both inside the ramiro pool")
                .isEqualTo(2);
    }

    private static Dispatcher failOnceDispatcher(int failureStatus) {
        AtomicInteger calls = new AtomicInteger();
        return new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                return calls.getAndIncrement() == 0
                        ? new MockResponse().setResponseCode(failureStatus)
                        : new MockResponse().setResponseCode(200).setBody("ok");
            }
        };
    }

    // -----------------------------------------------------------------------
    // P4 - the pipeline does not touch X-Tpi-Variant
    // -----------------------------------------------------------------------

    @Test
    void p4_X_Tpi_Variant_reaches_the_destination_intact_and_is_not_reserved() throws Exception {
        seedOrganizationStatus(redis, TEST_ORGANIZATION_ID, "ACTIVE");
        client.get().uri("/api/users/profile/x")
                .header("Authorization", "Bearer " + TokenFactory.service(
                        "cursos-service", "users-service", "users.profile.read",
                        builder -> builder.claim("org_id", TEST_ORGANIZATION_ID)))
                .header(VARIANT_HEADER, "ramiro")
                .exchange().expectStatus().isOk();

        RecordedRequest received = requestToAnyRamiro();
        assertThat(received.getHeader(VARIANT_HEADER)).isEqualTo("ramiro");
        assertThat(IdentityHeaders.RESERVED).doesNotContain(VARIANT_HEADER);
    }

    // -----------------------------------------------------------------------
    // P3 - the bulkhead separates the lanes
    // -----------------------------------------------------------------------

    @Test
    void p3_a_HUNG_variant_does_not_consume_the_stable_lane_bulkhead() throws Exception {
        CountDownLatch atDestination = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        BROKEN.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) throws InterruptedException {
                atDestination.countDown();
                release.await(10, TimeUnit.SECONDS);
                return new MockResponse().setResponseCode(200).setBody("late");
            }
        });

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<?> variant = executor.submit(() -> ping("broken").expectStatus().isOk());

            assertThat(atDestination.await(5, TimeUnit.SECONDS))
                    .as("the variant request reached the destination and holds its bulkhead permit")
                    .isTrue();

            // The same serviceId, a different lane: the stable request must be
            // served even though the variant lane is saturated (max=1).
            ping().expectStatus().isOk()
                    .expectHeader().doesNotExist(ServedByHeaderFilter.SERVED_BY_HEADER);

            release.countDown();
            variant.get(10, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }

}
