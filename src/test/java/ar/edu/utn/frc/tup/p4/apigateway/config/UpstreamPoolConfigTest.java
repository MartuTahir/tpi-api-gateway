package ar.edu.utn.frc.tup.p4.apigateway.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.context.properties.bind.PropertySourcesPlaceholdersResolver;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.cloud.gateway.config.HttpClientProperties;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Pins the upstream pool settings of application.yml without starting the
 * context (no Redis needed): idle connections must be dropped by the gateway
 * before the upstream or a NAT closes them silently, otherwise the next
 * request fails with PrematureCloseException and feeds the circuit breaker.
 */
class UpstreamPoolConfigTest {

    private static HttpClientProperties.Pool pool(Map<String, Object> env) throws IOException {
        List<PropertySource<?>> yaml = new YamlPropertySourceLoader()
                .load("application", new ClassPathResource("application.yml"));
        MutablePropertySources sources = new MutablePropertySources();
        sources.addFirst(new MapPropertySource("env", env));
        yaml.forEach(sources::addLast);
        HttpClientProperties properties = new Binder(ConfigurationPropertySources.from(sources), new PropertySourcesPlaceholdersResolver(sources))
                .bind("spring.cloud.gateway.server.webflux.httpclient", HttpClientProperties.class)
                .get();
        return properties.getPool();
    }

    @Test
    void idle_connections_are_evicted_by_default() throws IOException {
        HttpClientProperties.Pool pool = pool(Map.of());

        assertThat(pool.getMaxIdleTime()).isEqualTo(Duration.ofSeconds(20));
        assertThat(pool.getMaxLifeTime()).isEqualTo(Duration.ofMinutes(5));
        assertThat(pool.getEvictionInterval()).isEqualTo(Duration.ofSeconds(10));
    }

    @Test
    void the_pool_values_can_be_overridden_through_the_environment() throws IOException {
        HttpClientProperties.Pool pool = pool(Map.of(
                "GATEWAY_POOL_MAX_IDLE_TIME", "15s",
                "GATEWAY_POOL_MAX_LIFE_TIME", "2m",
                "GATEWAY_POOL_EVICTION_INTERVAL", "5s"));

        assertThat(pool.getMaxIdleTime()).isEqualTo(Duration.ofSeconds(15));
        assertThat(pool.getMaxLifeTime()).isEqualTo(Duration.ofMinutes(2));
        assertThat(pool.getEvictionInterval()).isEqualTo(Duration.ofSeconds(5));
    }
}
