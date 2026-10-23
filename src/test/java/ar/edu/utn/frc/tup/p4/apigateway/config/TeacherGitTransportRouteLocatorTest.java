package ar.edu.utn.frc.tup.p4.apigateway.config;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.GatewayRoutingProperties;
import ar.edu.utn.frc.tup.p4.apigateway.config.properties.TeacherGitTransportProperties;
import ar.edu.utn.frc.tup.p4.apigateway.routing.TeacherGitRoutes;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.route.RouteLocator;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TeacherGitTransportRouteLocatorTest {

    private static final GatewayRoutingProperties ALLOWLISTED = new GatewayRoutingProperties(
            List.of("users-service", "practical-challenge-service"), "-service", "/api");

    @Test
    void all_teacher_routes_are_gated_by_the_exact_service_id() {
        RouteLocator routes = locator().teacherGitTransportRoutes(
                new GatewayRoutingProperties(List.of("users-service"), "-service", "/api"), properties());

        assertThat(routes.getRoutes().collectList().block()).isEmpty();
    }

    @Test
    void routes_are_stable_filterless_and_carry_the_desktop_profiles() {
        List<Route> routes = locator().teacherGitTransportRoutes(ALLOWLISTED, properties())
                .getRoutes().collectList().block();

        assertThat(routes).extracting(Route::getId).containsExactly(
                TeacherGitRoutes.GIT_ID, TeacherGitRoutes.EXCHANGE_ID, TeacherGitRoutes.MANAGEMENT_ID);
        assertThat(routes).allSatisfy(route -> {
            assertThat(route.getOrder()).isEqualTo(-3);
            assertThat(route.getUri().toString()).isEqualTo("lb://practical-challenge-service");
            assertThat(route.getFilters()).isEmpty();
        });
        Route git = routes.getFirst();
        Route exchange = routes.get(1);
        Route management = routes.get(2);
        assertThat(git.getMetadata()).containsEntry(TeacherGitRoutes.METADATA_KEY, TeacherGitRoutes.GIT)
                .containsEntry("connect-timeout", 5000)
                .containsEntry("response-timeout", 300000L);
        assertThat(exchange.getMetadata()).containsEntry(TeacherGitRoutes.METADATA_KEY, TeacherGitRoutes.EXCHANGE)
                .containsEntry("response-timeout", 30000L);
        assertThat(management.getMetadata()).containsEntry(TeacherGitRoutes.METADATA_KEY, TeacherGitRoutes.MANAGEMENT);
    }

    private TeacherGitTransportRouteLocator locator() {
        return new TeacherGitTransportRouteLocator();
    }

    private TeacherGitTransportProperties properties() {
        return new TeacherGitTransportProperties(50, Duration.ofSeconds(300), Duration.ofSeconds(300),
                Duration.ofMinutes(30), Duration.ofSeconds(5), 52428800L, Duration.ofSeconds(30),
                1048576L, Duration.ofSeconds(5), Duration.ofSeconds(10));
    }
}
