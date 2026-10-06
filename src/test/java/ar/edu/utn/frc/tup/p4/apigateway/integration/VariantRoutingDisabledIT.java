package ar.edu.utn.frc.tup.p4.apigateway.integration;

import ar.edu.utn.frc.tup.p4.apigateway.loadbalancer.ServedByHeaderFilter;
import ar.edu.utn.frc.tup.p4.apigateway.support.VariantGatewayTest;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static ar.edu.utn.frc.tup.p4.apigateway.loadbalancer.VariantServiceInstanceListSupplier.VARIANT_HEADER;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Compatibility control: with {@code gateway.variants.enabled=false} (the
 * default) the header is ignored, no {@code X-Tpi-Served-By} is emitted and the
 * stock round-robin keeps using every instance, hinted or not.
 */
class VariantRoutingDisabledIT extends VariantGatewayTest {

    @Autowired
    CircuitBreakerRegistry circuitBreakerRegistry;

    @DynamicPropertySource
    static void variantsDisabled(DynamicPropertyRegistry r) {
        r.add("gateway.variants.enabled", () -> "false");
    }

    @AfterEach
    void resetBreakers() {
        circuitBreakerRegistry.getAllCircuitBreakers().forEach(CircuitBreaker::reset);
    }

    @Test
    void flag_OFF_ignores_the_variant_header_and_round_robins_every_instance() {
        int[] before = counts();

        for (int i = 0; i < 10; i++) {
            client.get().uri("/api/users/public/ping").header(VARIANT_HEADER, "ramiro")
                    .exchange().expectStatus().isOk()
                    .expectHeader().doesNotExist(ServedByHeaderFilter.SERVED_BY_HEADER);
        }

        assertThat(deltas(before)).containsExactly(2, 2, 2, 2, 2);
    }

    @Test
    void flag_OFF_without_the_header_also_round_robins_every_instance() {
        int[] before = counts();

        for (int i = 0; i < 10; i++) {
            client.get().uri("/api/users/public/ping")
                    .exchange().expectStatus().isOk()
                    .expectHeader().doesNotExist(ServedByHeaderFilter.SERVED_BY_HEADER);
        }

        assertThat(deltas(before)).containsExactly(2, 2, 2, 2, 2);
    }

    private static int[] counts() {
        return new int[] {
                DESTINATION.getRequestCount(),
                RAMIRO_A.getRequestCount(),
                RAMIRO_B.getRequestCount(),
                QA.getRequestCount(),
                BROKEN.getRequestCount(),
        };
    }

    private static int[] deltas(int[] before) {
        int[] now = counts();
        int[] delta = new int[now.length];
        for (int i = 0; i < now.length; i++) {
            delta[i] = now[i] - before[i];
        }
        return delta;
    }

}
