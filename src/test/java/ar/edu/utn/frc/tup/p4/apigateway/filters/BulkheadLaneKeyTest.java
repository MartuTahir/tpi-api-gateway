package ar.edu.utn.frc.tup.p4.apigateway.filters;

import ar.edu.utn.frc.tup.p4.apigateway.loadbalancer.VariantLanes;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.route.Route;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Unit tests for the bulkhead key: the stable lane keeps the serviceId, the
 * variant lane gets its own key, so a saturated variant cannot consume the
 * stable permits.
 */
class BulkheadLaneKeyTest {

    @Test
    void the_stable_route_key_is_the_service_id() {
        Route route = Route.async()
                .id("allowlist-users-service")
                .uri("lb://users-service")
                .order(0)
                .predicate(exchange -> true)
                .build();

        assertThat(BulkheadFilter.bulkheadKey(route, "users-service")).isEqualTo("users-service");
    }

    @Test
    void the_variant_route_key_carries_the_lane_suffix() {
        Route route = Route.async()
                .id("allowlist-users-service-variant")
                .uri("lb://users-service")
                .order(-1)
                .metadata(VariantLanes.METADATA_KEY, VariantLanes.VARIANT)
                .predicate(exchange -> true)
                .build();

        assertThat(BulkheadFilter.bulkheadKey(route, "users-service")).isEqualTo("users-service.variant");
        assertThat(BulkheadFilter.bulkheadKey(route, "users-service"))
                .isNotEqualTo(BulkheadFilter.bulkheadKey(
                        Route.async()
                                .id("allowlist-users-service")
                                .uri("lb://users-service")
                                .order(0)
                                .predicate(exchange -> true)
                                .build(),
                        "users-service"));
    }

}
