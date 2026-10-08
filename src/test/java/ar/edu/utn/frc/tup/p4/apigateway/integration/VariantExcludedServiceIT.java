package ar.edu.utn.frc.tup.p4.apigateway.integration;

import ar.edu.utn.frc.tup.p4.apigateway.loadbalancer.ServedByHeaderFilter;
import ar.edu.utn.frc.tup.p4.apigateway.support.AbstractGatewayTest;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static ar.edu.utn.frc.tup.p4.apigateway.loadbalancer.VariantServiceInstanceListSupplier.VARIANT_HEADER;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * With the flag on and the default exclusion, a hinted request to
 * {@code users-service} is served as stable traffic and the header never reaches the micro.
 */
class VariantExcludedServiceIT extends AbstractGatewayTest {

    @DynamicPropertySource
    static void variantsEnabled(DynamicPropertyRegistry r) {
        r.add("gateway.variants.enabled", () -> "true");
        r.add("gateway.variants.hints", () -> "ramiro");
    }

    @Test
    void a_hinted_request_to_an_excluded_service_is_served_stable_and_loses_the_header() throws Exception {
        client.get().uri("/api/users/public/ping").header(VARIANT_HEADER, "ramiro")
                .exchange().expectStatus().isOk()
                .expectHeader().doesNotExist(ServedByHeaderFilter.SERVED_BY_HEADER);

        RecordedRequest received = lastRequestToDestination();
        assertThat(received.getHeader(VARIANT_HEADER)).isNull();
    }

    @Test
    void a_valid_variant_hint_on_assets_bypasses_the_variant_lane() throws Exception {
        client.get().uri("/api/users/public/assets/" + "a".repeat(64)).header(VARIANT_HEADER, "ramiro")
                .exchange().expectStatus().isOk()
                .expectHeader().doesNotExist(ServedByHeaderFilter.SERVED_BY_HEADER);

        RecordedRequest received = lastRequestToDestination();
        assertThat(received.getPath()).isEqualTo("/api/users/public/assets/" + "a".repeat(64));
        assertThat(received.getHeader(VARIANT_HEADER)).isNull();
    }
}
