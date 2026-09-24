package ar.edu.utn.frc.tup.p4.apigateway.config;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.GatewayRoutingProperties;
import org.springframework.cloud.gateway.filter.FilterDefinition;
import org.springframework.cloud.gateway.handler.predicate.PredicateDefinition;
import org.springframework.cloud.gateway.route.RouteDefinition;
import org.springframework.cloud.gateway.route.RouteDefinitionLocator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import reactor.core.publisher.Flux;

import java.net.URI;
import java.util.List;
import java.util.Map;

/**
 * Creates gateway routes from the typed service allowlist in
 * {@link GatewayRoutingProperties}. Routes preserve the original path and
 * use load-balanced service URIs, so unavailable allowlisted services reach
 * the configured fallback instead of appearing to be missing routes.
 */
@Configuration
public class AllowlistRouteLocator {

    /** Gateway routing and allowlist settings. */
    private final GatewayRoutingProperties props;

    /**
     * Creates a route locator backed by the configured allowlist.
     *
     * @param routingProperties gateway routing and allowlist settings
     */
    public AllowlistRouteLocator(GatewayRoutingProperties routingProperties) {
        this.props = routingProperties;
    }

    /**
     * Bean that Spring Cloud Gateway consumes to build the route table.
     * It returns a {@code Flux} of definitions, one per serviceId present in
     * the allowlist.
     *
     * @return locator that publishes the allowlisted route definitions
     */
    @Bean
    public RouteDefinitionLocator allowlistRouteDefinitions() {
        List<RouteDefinition> definitions = props.allowlist().stream()
                .map(this::routeFor)
                .toList();
        return () -> Flux.fromIterable(definitions);
    }

    /**
     * users-service -> route {@code id=allowlist-users-service},
     * {@code uri=lb://users-service}, {@code Path=/api/users/**}, path NOT
     * rewritten (R7), own CircuitBreaker named after the serviceId.
     *
     * @param serviceId discovery identifier of the destination service
     * @return route definition for the allowlisted service
     */
    @SuppressWarnings("PMD.UnusedPrivateMethod")
    private RouteDefinition routeFor(String serviceId) {
        RouteDefinition def = new RouteDefinition();
        def.setId("allowlist-" + serviceId);
        def.setUri(URI.create("lb://" + serviceId));
        def.setPredicates(List.of(new PredicateDefinition(
                "Path=" + props.pathPrefix() + "/" + props.serviceIdToPathSegment(serviceId) + "/**")));
        def.setFilters(List.of(circuitBreakerFor(serviceId)));
        return def;
    }

    // Per-route filters and default-filters are indexed independently: SCG's
    // RouteDefinitionRouteLocator.loadGatewayFilters() assigns each list its
    // own order starting at 1, so this CircuitBreaker (index 0 -> order 1)
    // and the default Retry (also order 1) land EQUAL. getFilters() adds the
    // default-filters list first, then this route's filters, and its final
    // AnnotationAwareOrderComparator.sort() is a stable sort (java.util
    // TimSort) -- so equal orders keep insertion order. Retry stays first
    // (outer), this breaker second (inner), matching application.yml's
    // documented chain. Verified by decompiling
    // spring-cloud-gateway-server-webflux 5.0.3's RouteDefinitionRouteLocator.
    /**
     * Builds this route's own CircuitBreaker filter definition.
     *
     * @param serviceId discovery identifier, also used as the breaker name
     * @return filter definition wired to the shared fallback
     */
    private FilterDefinition circuitBreakerFor(String serviceId) {
        FilterDefinition breaker = new FilterDefinition("CircuitBreaker");
        breaker.setArgs(Map.of(
                "name", serviceId,
                "fallbackUri", "forward:/fallback/servicio",
                "statusCodes", "500,502,503,504"));
        return breaker;
    }
}
