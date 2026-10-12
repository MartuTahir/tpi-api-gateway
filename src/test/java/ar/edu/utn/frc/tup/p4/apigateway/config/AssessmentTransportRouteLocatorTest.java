package ar.edu.utn.frc.tup.p4.apigateway.config;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.AssessmentTransportProperties;
import ar.edu.utn.frc.tup.p4.apigateway.config.properties.GatewayRoutingProperties;
import ar.edu.utn.frc.tup.p4.apigateway.routing.AssessmentTransportRoutes;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.route.RouteLocator;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class AssessmentTransportRouteLocatorTest {

    private static final GatewayRoutingProperties ALLOWLISTED = new GatewayRoutingProperties(
            List.of("users-service", "practical-challenge-service"), "-service", "/api");

    @Test
    void git_route_is_gated_by_allowlist_even_when_other_services_are_present() {
        AssessmentTransportRouteLocator locator = new AssessmentTransportRouteLocator();
        RouteLocator routes = locator.assessmentTransportRoutes(
                new GatewayRoutingProperties(List.of("users-service"), "-service", "/api"), properties(false, ""));

        assertThat(routes.getRoutes().collectList().block()).isEmpty();
    }

    @Test
    void git_route_has_fixed_stable_precedence_and_no_route_level_retry_or_breaker() {
        AssessmentTransportRouteLocator locator = new AssessmentTransportRouteLocator();
        List<Route> routes = locator.assessmentTransportRoutes(ALLOWLISTED, properties(false, ""))
                .getRoutes().collectList().block();

        assertThat(routes).hasSize(1);
        Route git = routes.getFirst();
        assertThat(git.getId()).isEqualTo(AssessmentTransportRoutes.GIT_ID);
        assertThat(git.getUri().toString()).isEqualTo("lb://practical-challenge-service");
        assertThat(git.getOrder()).isEqualTo(-3);
        assertThat(git.getMetadata()).containsEntry(AssessmentTransportRoutes.METADATA_KEY, "git")
                .containsEntry("connect-timeout", 5000)
                .containsEntry("response-timeout", 300000L);
        assertThat(git.getFilters()).isEmpty();
    }

    @Test
    void blank_sse_path_leaves_the_staged_route_absent() {
        AssessmentTransportRouteLocator locator = new AssessmentTransportRouteLocator();

        List<Route> routes = locator.assessmentTransportRoutes(ALLOWLISTED, properties(false, ""))
                .getRoutes().collectList().block();

        assertThat(routes).extracting(Route::getId).containsExactly(AssessmentTransportRoutes.GIT_ID);
    }

    @Test
    void a_configured_sse_route_is_stable_and_uses_its_own_metadata() {
        AssessmentTransportRouteLocator locator = new AssessmentTransportRouteLocator();
        List<Route> routes = locator.assessmentTransportRoutes(ALLOWLISTED,
                properties(false, "/api/practical-challenge/assessment/ai/events/**"))
                .getRoutes().collectList().block();

        assertThat(routes).extracting(Route::getId)
                .containsExactly(AssessmentTransportRoutes.GIT_ID, AssessmentTransportRoutes.SSE_ID);
        Route sse = routes.getLast();
        assertThat(sse.getOrder()).isEqualTo(-3);
        assertThat(sse.getMetadata()).containsEntry(AssessmentTransportRoutes.METADATA_KEY, "sse")
                .containsEntry("response-timeout", 300000L);
        assertThat(sse.getFilters()).isEmpty();
    }

    private AssessmentTransportProperties properties(boolean sseEnabled, String ssePath) {
        return new AssessmentTransportProperties(50, Duration.ofSeconds(300), Duration.ofSeconds(300),
                Duration.ofSeconds(5), sseEnabled, ssePath, 50, Duration.ofSeconds(300), Duration.ofSeconds(300),
                Duration.ofSeconds(5), Duration.ofSeconds(5), Duration.ofSeconds(10), java.time.Duration.ofMinutes(30), java.time.Duration.ofMinutes(60));
    }
}
