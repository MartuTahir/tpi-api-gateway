package ar.edu.utn.frc.tup.p4.apigateway.config;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.GatewayRoutingProperties;
import ar.edu.utn.frc.tup.p4.apigateway.config.properties.ResilienceProperties;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.filter.FilterDefinition;
import org.springframework.cloud.gateway.route.RouteDefinition;
import org.springframework.cloud.gateway.route.RouteDefinitionLocator;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Unit test, no Spring context: each generated route must carry its OWN
 * CircuitBreaker filter, so opening one destination's breaker cannot leak
 * into another (audit finding "Gateway resilience couples all destinations").
 */
class AllowlistRouteLocatorTest {

    private final GatewayRoutingProperties props = new GatewayRoutingProperties(
            List.of("users-service", "cursos-service"), "-service", "/api");

    private final AllowlistRouteLocator locator = new AllowlistRouteLocator(props);

    private List<RouteDefinition> definitions() {
        RouteDefinitionLocator routeDefinitionLocator = locator.allowlistRouteDefinitions();
        return routeDefinitionLocator.getRouteDefinitions().collectList().block();
    }

    @Test
    void each_generated_route_carries_a_circuit_breaker_named_after_its_own_service() {
        for (RouteDefinition def : definitions()) {
            String serviceId = def.getUri().getHost();
            FilterDefinition breaker = circuitBreakerOf(def);

            assertThat(breaker.getArgs())
                    .as("route %s", def.getId())
                    .containsEntry("name", def.getId().endsWith("-public-assets") ? "users-service-assets" : serviceId)
                    .containsEntry("fallbackUri", "forward:/fallback/servicio")
                    .containsEntry("statusCodes", "500,502,503,504");
        }
    }

    @Test
    void the_users_service_and_cursos_service_breakers_are_NOT_the_same_name() {
        List<RouteDefinition> defs = definitions();
        String usersBreaker = circuitBreakerOf(byServiceId(defs, "users-service")).getArgs().get("name");
        String cursosBreaker = circuitBreakerOf(byServiceId(defs, "cursos-service")).getArgs().get("name");

        assertThat(usersBreaker).isNotEqualTo(cursosBreaker);
        assertThat(usersBreaker).isEqualTo("users-service");
        assertThat(cursosBreaker).isEqualTo("cursos-service");
    }

    @Test
    void assets_route_has_its_own_timeout_and_isolated_breaker() {
        AllowlistRouteLocator configured = new AllowlistRouteLocator(props,
                new ar.edu.utn.frc.tup.p4.apigateway.config.properties.VariantProperties(false));
        List<RouteDefinition> defs = configured.allowlistRouteDefinitions().getRouteDefinitions().collectList().block();

        RouteDefinition assets = defs.stream().filter(d -> d.getId().endsWith("-public-assets")).findFirst().orElseThrow();
        RouteDefinition users = defs.stream().filter(d -> d.getId().equals("allowlist-users-service")).findFirst().orElseThrow();

        assertThat(assets.getUri().toString()).isEqualTo("lb://users-service");
        assertThat(assets.getPredicates()).anySatisfy(predicate ->
                assertThat(predicate.getArgs().values()).contains("/api/users/public/assets/**"));
        assertThat(circuitBreakerOf(assets).getArgs()).containsEntry("name", "users-service-assets");
        assertThat(routeTimeoutOf(assets).getArgs()).containsEntry("timeout", "PT30S");
        assertThat(routeTimeoutOf(users).getArgs()).containsEntry("timeout", "PT3S");
    }

    @Test
    void every_generated_users_route_has_its_own_timeout_and_assets_is_the_only_longer_route() {
        AllowlistRouteLocator configured = new AllowlistRouteLocator(props,
                new ar.edu.utn.frc.tup.p4.apigateway.config.properties.VariantProperties(true, null, null, List.of()));

        List<RouteDefinition> usersRoutes = configured.allowlistRouteDefinitions().getRouteDefinitions()
                .collectList().block().stream()
                .filter(def -> "users-service".equals(def.getUri().getHost()))
                .toList();

        assertThat(usersRoutes).extracting(RouteDefinition::getId)
                .containsExactly("allowlist-users-service-public-assets", "allowlist-users-service-variant",
                        "allowlist-users-service");
        for (RouteDefinition route : usersRoutes) {
            assertThat(routeTimeoutOf(route).getArgs())
                    .as("route %s", route.getId())
                    .containsEntry("timeout", route.getId().endsWith("-public-assets") ? "PT30S"
                            : route.getId().endsWith("-variant") ? "PT28S" : "PT3S");
        }
    }

    @Test
    void the_resilience_properties_constructor_uses_the_configured_route_deadlines() {
        ResilienceProperties resilience = new ResilienceProperties(20, 50, java.time.Duration.ofSeconds(10), 3,
                java.time.Duration.ofSeconds(3), java.time.Duration.ofSeconds(30), java.time.Duration.ofHours(1), false,
                java.time.Duration.ofSeconds(5), java.time.Duration.ofSeconds(10));
        AllowlistRouteLocator configured = new AllowlistRouteLocator(props,
                new ar.edu.utn.frc.tup.p4.apigateway.config.properties.VariantProperties(false), resilience);

        List<RouteDefinition> definitions = configured.allowlistRouteDefinitions().getRouteDefinitions()
                .collectList().block();

        assertThat(routeTimeoutOf(definitions.stream().filter(d -> d.getId().equals("allowlist-users-service"))
                .findFirst().orElseThrow()).getArgs()).containsEntry("timeout", "PT3S");
        assertThat(routeTimeoutOf(definitions.stream().filter(d -> d.getId().endsWith("-public-assets"))
                .findFirst().orElseThrow()).getArgs()).containsEntry("timeout", "PT30S");
    }

    private RouteDefinition byServiceId(List<RouteDefinition> defs, String serviceId) {
        return defs.stream()
                .filter(d -> ("allowlist-" + serviceId).equals(d.getId()))
                .findFirst()
                .orElseThrow();
    }

    private FilterDefinition circuitBreakerOf(RouteDefinition def) {
        Optional<FilterDefinition> breaker = def.getFilters().stream()
                .filter(f -> "CircuitBreaker".equals(f.getName()))
                .findFirst();
        assertThat(breaker).as("route %s has a CircuitBreaker filter", def.getId()).isPresent();
        return breaker.get();
    }

    private FilterDefinition routeTimeoutOf(RouteDefinition def) {
        return def.getFilters().stream().filter(f -> "RouteTimeout".equals(f.getName())).findFirst().orElseThrow();
    }
}
