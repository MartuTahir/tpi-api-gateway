package ar.edu.utn.frc.tup.p4.apigateway.config;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.GatewayRoutingProperties;
import ar.edu.utn.frc.tup.p4.apigateway.config.properties.VariantProperties;
import ar.edu.utn.frc.tup.p4.apigateway.loadbalancer.VariantLanes;
import ar.edu.utn.frc.tup.p4.apigateway.loadbalancer.VariantLaneRoutePredicateFactory;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.filter.FilterDefinition;
import org.springframework.cloud.gateway.handler.predicate.PredicateDefinition;
import org.springframework.cloud.gateway.route.RouteDefinition;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Unit tests for the route lanes: the stable route must be byte-for-byte the
 * same with the flag on and off, and the variant lane must only exist (and be
 * evaluated first) while {@code gateway.variants.enabled=true}.
 */
class VariantAllowlistRouteLocatorTest {

    private static final String STABLE_ID = "allowlist-users-service";
    private static final String VARIANT_ID = "allowlist-users-service-variant";
    private static final String ASSETS_ID = "allowlist-users-service-public-assets";

    private final GatewayRoutingProperties props =
            new GatewayRoutingProperties(List.of("users-service"), "-service", "/api");

    private List<RouteDefinition> definitions(boolean enabled) {
        AllowlistRouteLocator locator = new AllowlistRouteLocator(props,
                new VariantProperties(enabled, null, null, List.of()));
        return locator.allowlistRouteDefinitions().getRouteDefinitions().collectList().block();
    }

    private static RouteDefinition byId(List<RouteDefinition> definitions, String id) {
        return definitions.stream().filter(def -> id.equals(def.getId())).findFirst().orElseThrow();
    }

    private static FilterDefinition breakerOf(RouteDefinition definition) {
        Optional<FilterDefinition> breaker = definition.getFilters().stream()
                .filter(filter -> "CircuitBreaker".equals(filter.getName()))
                .findFirst();
        assertThat(breaker).as("route %s has a CircuitBreaker filter", definition.getId()).isPresent();
        return breaker.get();
    }

    private static PredicateDefinition predicateOf(RouteDefinition definition, String name) {
        Optional<PredicateDefinition> predicate = definition.getPredicates().stream()
                .filter(item -> name.equals(item.getName()))
                .findFirst();
        assertThat(predicate).as("route %s has a %s predicate", definition.getId(), name).isPresent();
        return predicate.get();
    }

    @Test
    void flag_OFF_keeps_the_stable_route_and_specific_assets_route() {
        List<RouteDefinition> definitions = definitions(false);

        assertThat(definitions).hasSize(2);
        RouteDefinition stable = byId(definitions, STABLE_ID);
        RouteDefinition assets = byId(definitions, ASSETS_ID);
        assertThat(stable.getUri()).hasToString("lb://users-service");
        assertThat(breakerOf(stable).getArgs()).containsEntry("name", "users-service");
        assertThat(stable.getMetadata()).isEmpty();
        assertThat(assets.getUri()).isEqualTo(stable.getUri());
        assertThat(assets.getOrder()).isLessThan(stable.getOrder());
    }

    @Test
    void flag_ON_adds_the_variant_lane_with_its_own_breaker_and_lane_metadata() {
        List<RouteDefinition> definitions = definitions(true);

        assertThat(definitions).hasSize(3);
        RouteDefinition stable = byId(definitions, STABLE_ID);
        RouteDefinition variant = byId(definitions, VARIANT_ID);

        assertThat(variant.getUri()).isEqualTo(stable.getUri());
        assertThat(breakerOf(variant).getArgs())
                .containsEntry("name", "users-service.variant")
                .containsEntry("fallbackUri", "forward:/fallback/servicio");
        assertThat(variant.getMetadata()).containsEntry(VariantLanes.METADATA_KEY, VariantLanes.VARIANT);
        assertThat(variant.getFilters()).anySatisfy(filter ->
                assertThat(filter.getName()).isEqualTo("RouteTimeout"));
        assertThat(predicateOf(variant, "Path")).isEqualTo(predicateOf(stable, "Path"));

        PredicateDefinition lane = predicateOf(variant, VariantLaneRoutePredicateFactory.NAME);
        assertThat(lane.getArgs()).as("the factory only needs to know which service the lane is for")
                .containsExactly(Map.entry("serviceId", "users-service"));
    }

    @Test
    void variant_route_uses_the_configured_lane_timeout() {
        AllowlistRouteLocator locator = new AllowlistRouteLocator(props,
                new VariantProperties(true, java.time.Duration.ofSeconds(19), null, List.of()));
        RouteDefinition variant = byId(locator.allowlistRouteDefinitions().getRouteDefinitions()
                .collectList().block(), VARIANT_ID);
        assertThat(variant.getFilters()).filteredOn(filter -> "RouteTimeout".equals(filter.getName()))
                .singleElement().satisfies(filter -> assertThat(filter.getArgs()).containsEntry("timeout", "PT19S"));
    }

    @Test
    void the_STABLE_route_definition_is_identical_with_the_flag_on_and_off() {
        RouteDefinition off = byId(definitions(false), STABLE_ID);
        RouteDefinition on = byId(definitions(true), STABLE_ID);

        assertThat(on.getId()).isEqualTo(off.getId());
        assertThat(on.getUri()).isEqualTo(off.getUri());
        assertThat(on.getOrder()).isEqualTo(off.getOrder());
        assertThat(on.getPredicates()).isEqualTo(off.getPredicates());
        assertThat(on.getFilters()).isEqualTo(off.getFilters());
        assertThat(on.getMetadata()).isEqualTo(off.getMetadata());
    }

    @Test
    void an_excluded_service_gets_no_variant_lane_even_with_the_flag_on() {
        AllowlistRouteLocator locator = new AllowlistRouteLocator(props,
                new VariantProperties(true, null, null, List.of("users-service")));

        List<RouteDefinition> definitions =
                locator.allowlistRouteDefinitions().getRouteDefinitions().collectList().block();

        assertThat(definitions).extracting(RouteDefinition::getId).containsExactly(ASSETS_ID, STABLE_ID);
    }

    @Test
    void the_lane_breaker_does_not_convert_status_codes_but_the_stable_one_still_does() {
        List<RouteDefinition> definitions = definitions(true);

        assertThat(breakerOf(byId(definitions, VARIANT_ID)).getArgs()).doesNotContainKey("statusCodes");
        assertThat(breakerOf(byId(definitions, STABLE_ID)).getArgs())
                .containsEntry("statusCodes", "500,502,503,504");
    }

    @Test
    void the_variant_lane_is_evaluated_BEFORE_the_stable_route() {
        List<RouteDefinition> definitions = definitions(true);
        RouteDefinition stable = byId(definitions, STABLE_ID);
        RouteDefinition variant = byId(definitions, VARIANT_ID);

        assertThat(variant.getOrder()).isLessThan(stable.getOrder());
        assertThat(definitions.get(0).getId()).isEqualTo(ASSETS_ID);
        assertThat(definitions.get(1).getId()).isEqualTo(VARIANT_ID);
    }

    @Test
    void an_assets_request_does_not_match_the_variant_lane_even_with_a_valid_hint() {
        List<RouteDefinition> definitions = definitions(true);
        RouteDefinition assets = byId(definitions, ASSETS_ID);
        RouteDefinition variant = byId(definitions, VARIANT_ID);

        assertThat(assets.getOrder()).isLessThan(variant.getOrder());
        assertThat(assets.getPredicates()).extracting(PredicateDefinition::getArgs)
                .anySatisfy(args -> assertThat(args.values()).contains("/api/users/public/assets/**"));
        assertThat(assets.getMetadata()).doesNotContainKey(VariantLanes.METADATA_KEY);
    }

}
