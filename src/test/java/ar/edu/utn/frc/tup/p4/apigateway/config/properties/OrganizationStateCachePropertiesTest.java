package ar.edu.utn.frc.tup.p4.apigateway.config.properties;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.time.Duration;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Verifies the documented organization-state cache knobs bind from configuration. */
class OrganizationStateCachePropertiesTest {

    @Test
    void defaults_match_the_documented_ttl_and_bound() throws IOException {
        OrganizationStateCacheProperties properties = properties(Map.of());

        assertThat(properties.ttl()).isEqualTo(Duration.ofSeconds(3));
        assertThat(properties.maxSize()).isEqualTo(10_000);
    }

    @Test
    void ttl_and_maximum_size_can_be_overridden() throws IOException {
        OrganizationStateCacheProperties properties = properties(Map.of(
                "GATEWAY_ORGANIZATION_STATE_CACHE_TTL", "7s",
                "GATEWAY_ORGANIZATION_STATE_CACHE_MAX_SIZE", "256"));

        assertThat(properties.ttl()).isEqualTo(Duration.ofSeconds(7));
        assertThat(properties.maxSize()).isEqualTo(256);
    }

    private OrganizationStateCacheProperties properties(Map<String, Object> overrides) throws IOException {
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        environment.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        environment.getPropertySources().addFirst(new MapPropertySource("overrides", overrides));
        for (var source : new YamlPropertySourceLoader().load("application", new ClassPathResource("application.yml"))) {
            environment.getPropertySources().addLast(source);
        }
        return Binder.get(environment).bind("gateway.organization-state-cache", OrganizationStateCacheProperties.class)
                .orElseThrow(() -> new IllegalStateException("Missing organization-state-cache configuration"));
    }
}
