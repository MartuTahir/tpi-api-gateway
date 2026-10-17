package ar.edu.utn.frc.tup.p4.apigateway.config.properties;

import ar.edu.utn.frc.tup.p4.apigateway.routing.PublicRouteMatcher;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.server.PathContainer;
import org.springframework.web.util.pattern.PathPatternParser;

import java.io.IOException;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Pins the anonymous attendance scan route: public by convention and capped per IP. */
class AttendanceScanRateLimitPropertiesTest {

    private static final String SCAN_PATH = "/api/course/public/attendance/claims";

    @Test
    void the_scan_is_public_without_a_dedicated_allow_rule() {
        assertThat(new PublicRouteMatcher().isPublic("/api/course/public/attendance/claims")).isTrue();
        assertThat(new PublicRouteMatcher().isPublic("/api/course/attendance/confirm")).isFalse();
    }

    @Test
    void the_scan_has_a_per_ip_budget_by_default() throws IOException {
        assertThat(properties(Map.of()).expensiveRoutes())
                .contains(new RateLimitProperties.ExpensiveRoute(SCAN_PATH, "IP", 600, 300));
    }

    @Test
    void no_earlier_expensive_route_shadows_the_scan() throws IOException {
        PathContainer path = PathContainer.parsePath(SCAN_PATH);

        var firstMatch = properties(Map.of()).expensiveRoutes().stream()
                .filter(route -> PathPatternParser.defaultInstance.parse(route.path()).matches(path))
                .findFirst();

        assertThat(firstMatch).map(RateLimitProperties.ExpensiveRoute::path).contains(SCAN_PATH);
    }

    @Test
    void the_budget_can_be_configured() throws IOException {
        Map<String, Object> overrides = Map.of(
                "RATE_LIMIT_ATTENDANCE_SCAN_CAPACITY", "200", "RATE_LIMIT_ATTENDANCE_SCAN_REFILL", "150");

        assertThat(properties(overrides).expensiveRoutes())
                .contains(new RateLimitProperties.ExpensiveRoute(SCAN_PATH, "IP", 200, 150));
    }

    private RateLimitProperties properties(Map<String, Object> overrides) throws IOException {
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        environment.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        environment.getPropertySources().addFirst(new MapPropertySource("overrides", overrides));
        for (var source : new YamlPropertySourceLoader().load("application", new ClassPathResource("application.yml"))) {
            environment.getPropertySources().addLast(source);
        }
        return Binder.get(environment).bind("gateway.rate-limit", RateLimitProperties.class)
                .orElseThrow(() -> new IllegalStateException("Missing rate-limit configuration"));
    }
}
