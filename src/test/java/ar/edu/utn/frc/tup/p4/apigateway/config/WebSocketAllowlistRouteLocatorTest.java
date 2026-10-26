package ar.edu.utn.frc.tup.p4.apigateway.config;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.GatewayRoutingProperties;
import ar.edu.utn.frc.tup.p4.apigateway.config.properties.ResilienceProperties;
import ar.edu.utn.frc.tup.p4.apigateway.config.properties.VariantProperties;
import ar.edu.utn.frc.tup.p4.apigateway.loadbalancer.VariantLanes;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.filter.FilterDefinition;
import org.springframework.cloud.gateway.route.RouteDefinition;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Unit tests for the opt-in chat WebSocket route (issue #75): with the flag
 * off the generated routes are exactly the current ones, and with it on the
 * dedicated route is evaluated before the assets, variant and stable routes.
 */
class WebSocketAllowlistRouteLocatorTest {

    private static final String WS_ID = "allowlist-notifications-service-chat-ws";
    private static final String STABLE_ID = "allowlist-notifications-service";

    private final GatewayRoutingProperties props = new GatewayRoutingProperties(
            List.of("users-service", "notifications-service"), "-service", "/api");

    private static ResilienceProperties resilience(boolean wsEnabled) {
        return new ResilienceProperties(20, 50, Duration.ofSeconds(10), 3,
                Duration.ofSeconds(3), Duration.ofSeconds(30), Duration.ofHours(1), wsEnabled,
                Duration.ofSeconds(5), Duration.ofSeconds(10));
    }

    private List<RouteDefinition> definitions(boolean wsEnabled) {
        AllowlistRouteLocator locator = new AllowlistRouteLocator(props, new VariantProperties(false),
                resilience(wsEnabled));
        return locator.allowlistRouteDefinitions().getRouteDefinitions().collectList().block();
    }

    @Test
    void flag_OFF_generates_exactly_the_routes_of_today() {
        List<RouteDefinition> definitions = definitions(false);

        assertThat(definitions).extracting(RouteDefinition::getId).containsExactly(
                "allowlist-users-service-public-assets", "allowlist-users-service", STABLE_ID);
        RouteDefinition stable = byId(definitions, STABLE_ID);
        assertThat(stable.getOrder()).isZero();
        assertThat(stable.getMetadata()).isEmpty();
        assertThat(stable.getFilters()).extracting(FilterDefinition::getName).containsExactly("CircuitBreaker");
        assertThat(breakerOf(stable).getArgs()).containsEntry("name", "notifications-service");
    }

    @Test
    void flag_ON_adds_the_websocket_route_before_the_stable_one() {
        List<RouteDefinition> definitions = definitions(true);

        assertThat(definitions).extracting(RouteDefinition::getId).containsExactly(
                "allowlist-users-service-public-assets", "allowlist-users-service", WS_ID, STABLE_ID);
        RouteDefinition ws = byId(definitions, WS_ID);
        RouteDefinition stable = byId(definitions, STABLE_ID);

        assertThat(ws.getUri()).hasToString("lb://notifications-service");
        assertThat(ws.getOrder()).isEqualTo(-3).isLessThan(stable.getOrder());
        assertThat(ws.getPredicates()).anySatisfy(predicate ->
                assertThat(predicate.getArgs().values()).contains("/api/notifications/chat/ws"));
        assertThat(breakerOf(ws).getArgs())
                .containsEntry("name", "notifications-service.ws")
                .containsEntry("fallbackUri", "forward:/fallback/servicio");
        assertThat(ws.getFilters()).extracting(FilterDefinition::getName).containsExactly("CircuitBreaker");
        assertThat(ws.getMetadata()).containsEntry(VariantLanes.METADATA_KEY, AllowlistRouteLocator.WS_LANE);

        assertThat(stable.getOrder()).isZero();
        assertThat(breakerOf(stable).getArgs()).containsEntry("name", "notifications-service");
        assertThat(stable.getFilters()).extracting(FilterDefinition::getName).containsExactly("CircuitBreaker");
    }

    @Test
    void flag_ON_does_not_add_the_route_when_notifications_is_not_allowlisted() {
        GatewayRoutingProperties onlyUsers = new GatewayRoutingProperties(
                List.of("users-service"), "-service", "/api");
        AllowlistRouteLocator locator = new AllowlistRouteLocator(onlyUsers, new VariantProperties(false),
                resilience(true));

        assertThat(locator.allowlistRouteDefinitions().getRouteDefinitions().collectList().block())
                .extracting(RouteDefinition::getId)
                .doesNotContain(WS_ID);
    }

    @Test
    void flag_ON_still_wins_over_the_assets_and_variant_lanes() {
        AllowlistRouteLocator locator = new AllowlistRouteLocator(props,
                new VariantProperties(true, null, null, List.of()), resilience(true));
        List<RouteDefinition> definitions = locator.allowlistRouteDefinitions().getRouteDefinitions()
                .collectList().block();

        RouteDefinition ws = byId(definitions, WS_ID);
        RouteDefinition assets = byId(definitions, "allowlist-users-service-public-assets");
        RouteDefinition variant = byId(definitions, "allowlist-notifications-service-variant");

        assertThat(ws.getOrder()).isLessThan(assets.getOrder());
        assertThat(ws.getOrder()).isLessThan(variant.getOrder());
    }

    private static RouteDefinition byId(List<RouteDefinition> definitions, String id) {
        return definitions.stream().filter(definition -> id.equals(definition.getId())).findFirst().orElseThrow();
    }

    private static FilterDefinition breakerOf(RouteDefinition definition) {
        Optional<FilterDefinition> breaker = definition.getFilters().stream()
                .filter(filter -> "CircuitBreaker".equals(filter.getName()))
                .findFirst();
        assertThat(breaker).as("route %s has a CircuitBreaker filter", definition.getId()).isPresent();
        return breaker.get();
    }
}
