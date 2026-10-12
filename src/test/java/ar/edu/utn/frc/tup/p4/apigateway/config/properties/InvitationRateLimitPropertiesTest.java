package ar.edu.utn.frc.tup.p4.apigateway.config.properties;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Pins invitation defaults and environment overrides in the production YAML. */
class InvitationRateLimitPropertiesTest {

    @Test
    void production_defaults_match_the_strict_and_relaxed_endpoint_budgets() throws IOException {
        RateLimitProperties properties = properties(Map.of());
        assertThat(properties.expensiveRoutes()).filteredOn(route -> route.path().contains("/invitations/"))
                .containsExactly(
                        route("register", 10, 10), route("resend-otp", 10, 10),
                        route("avatar-upload", 10, 10), route("verify-otp", 10, 10),
                        route("peek", 30, 30), route("redeem", 30, 30));
    }

    @Test
    void staff_endpoints_receive_per_ip_budgets_before_any_broader_users_matcher() throws IOException {
        var routes = properties(Map.of()).expensiveRoutes();
        assertThat(routes).filteredOn(route -> route.path().contains("/staff-invitations/"))
                .containsExactly(staffRoute("register", 10, 10), staffRoute("verify-otp", 10, 10),
                        staffRoute("resend-otp", 10, 10), staffRoute("peek", 30, 30));
        int broad = java.util.stream.IntStream.range(0, routes.size())
                .filter(index -> "/api/users/**".equals(routes.get(index).path())).findFirst().orElse(routes.size());
        assertThat(routes.subList(0, broad)).contains(staffRoute("register", 10, 10), staffRoute("peek", 30, 30));
    }

    private RateLimitProperties.ExpensiveRoute staffRoute(String endpoint, int capacity, int refill) {
        return new RateLimitProperties.ExpensiveRoute("/api/users/public/staff-invitations/" + endpoint,
                "IP", capacity, refill);
    }

    @Test
    void each_tier_can_be_configured_without_changing_registration() throws IOException {
        RateLimitProperties properties = properties(Map.of(
                "RATE_LIMIT_INVITATIONS_STRICT_CAPACITY", "12",
                "RATE_LIMIT_INVITATIONS_STRICT_REFILL", "8",
                "RATE_LIMIT_INVITATIONS_RELAXED_CAPACITY", "40",
                "RATE_LIMIT_INVITATIONS_RELAXED_REFILL", "25"));
        assertThat(properties.expensiveRoutes()).contains(
                route("register", 12, 8), route("resend-otp", 12, 8),
                route("avatar-upload", 12, 8), route("verify-otp", 12, 8),
                route("peek", 40, 25), route("redeem", 40, 25),
                new RateLimitProperties.ExpensiveRoute("/api/users/public/registration/**", "IP", 10, 10));
    }

    private RateLimitProperties.ExpensiveRoute route(String endpoint, int capacity, int refill) {
        return new RateLimitProperties.ExpensiveRoute("/api/users/public/invitations/" + endpoint,
                "IP", capacity, refill);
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
