package ar.edu.utn.frc.tup.p4.apigateway.filters;

import ar.edu.utn.frc.tup.p4.apigateway.config.AllowlistRouteLocator;
import ar.edu.utn.frc.tup.p4.apigateway.config.properties.BulkheadProperties;
import ar.edu.utn.frc.tup.p4.apigateway.loadbalancer.VariantLanes;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.route.Route;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Unit tests for the bulkhead key: the stable lane keeps the serviceId, the
 * variant lane gets its own key, so a saturated variant cannot consume the
 * stable permits, and the chat WebSocket lane gets its own key and limit.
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

    @Test
    void the_websocket_route_gets_its_own_key_and_its_own_limit() {
        Route stable = Route.async()
                .id("allowlist-notifications-service")
                .uri("lb://notifications-service")
                .order(0)
                .predicate(exchange -> true)
                .build();
        Route ws = Route.async()
                .id("allowlist-notifications-service-chat-ws")
                .uri("lb://notifications-service")
                .order(-3)
                .metadata(VariantLanes.METADATA_KEY, AllowlistRouteLocator.WS_LANE)
                .predicate(exchange -> true)
                .build();
        BulkheadProperties props = new BulkheadProperties(true, 64, 200, Duration.ZERO);

        assertThat(BulkheadFilter.bulkheadKey(ws, "notifications-service")).isEqualTo("notifications-service.ws");
        assertThat(BulkheadFilter.bulkheadKey(ws, "notifications-service"))
                .isNotEqualTo(BulkheadFilter.bulkheadKey(stable, "notifications-service"));
        assertThat(BulkheadFilter.maxConcurrentCallsFor(ws, props)).isEqualTo(200);
        assertThat(BulkheadFilter.maxConcurrentCallsFor(stable, props)).isEqualTo(64);
    }

}
