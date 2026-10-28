package ar.edu.utn.frc.tup.p4.apigateway.config.properties;

import ar.edu.utn.frc.tup.p4.apigateway.routing.PublicRouteMatcher;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Pins the public bounce webhook to its per-IP rate-limit configuration. */
class MailBounceRateLimitPropertiesTest {

    private static final String BOUNCE_PATH = "/api/notifications/mailing/bounces";

    @Test
    void the_bounce_webhook_is_public_and_has_a_per_ip_budget() throws IOException {
        assertThat(new PublicRouteMatcher().isPublic(BOUNCE_PATH)).isTrue();
        assertThat(properties(Map.of()).expensiveRoutes()).contains(
                new RateLimitProperties.ExpensiveRoute(BOUNCE_PATH, "IP", 600, 600));
    }

    @Test
    void the_bounce_budget_can_be_configured() throws IOException {
        RateLimitProperties properties = properties(Map.of(
                "RATE_LIMIT_MAIL_BOUNCE_CAPACITY", "12",
                "RATE_LIMIT_MAIL_BOUNCE_REFILL", "8"));

        assertThat(properties.expensiveRoutes()).contains(
                new RateLimitProperties.ExpensiveRoute(BOUNCE_PATH, "IP", 12, 8));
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
