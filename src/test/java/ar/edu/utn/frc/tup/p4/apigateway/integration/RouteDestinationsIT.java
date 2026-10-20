package ar.edu.utn.frc.tup.p4.apigateway.integration;

import ar.edu.utn.frc.tup.p4.apigateway.support.AbstractGatewayTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.route.RouteLocator;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Every route the gateway builds points at a service NAME, never at a host.
 *
 * <p>It reads the composite route table the running gateway actually uses:
 * the allowlist routes, the variant and assets lanes, the assessment
 * transport routes and the static JWKS route of {@code application.yml}. An
 * {@code http://host:port} destination would bypass discovery and the load
 * balancer, and would only work on the machine it was written for.
 */
class RouteDestinationsIT extends AbstractGatewayTest {

    @Autowired
    RouteLocator routeLocator;

    @Test
    void every_route_resolves_its_destination_through_the_load_balancer() {
        List<Route> routes = routeLocator.getRoutes().collectList().block();

        assertThat(routes).extracting(Route::getId)
                .as("the table covers the allowlist, assessment transport and the static JWKS route")
                .contains("allowlist-users-service", "jwks")
                .anySatisfy(id -> assertThat(id).startsWith("assessment"));
        assertThat(routes).allSatisfy(route -> {
            assertThat(route.getUri().getScheme()).as("route %s", route.getId()).isEqualTo("lb");
            assertThat(route.getUri().getHost()).as("route %s", route.getId()).endsWith("-service");
            assertThat(route.getUri().getPort()).as("route %s carries no port", route.getId()).isEqualTo(-1);
        });
    }
}
