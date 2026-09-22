package ar.edu.utn.frc.tup.p4.apigateway.config;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.GatewayRoutingProperties;
import org.springframework.cloud.gateway.handler.predicate.PredicateDefinition;
import org.springframework.cloud.gateway.route.RouteDefinition;
import org.springframework.cloud.gateway.route.RouteDefinitionLocator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import reactor.core.publisher.Flux;

import java.net.URI;
import java.util.List;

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
     * users-service -> route with {@code id=allowlist-users-service},
     * {@code uri=lb://users-service} and {@code Path=/api/users/**}.
     * No filters: R7, the path is NOT rewritten.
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
        return def;
    }
}
