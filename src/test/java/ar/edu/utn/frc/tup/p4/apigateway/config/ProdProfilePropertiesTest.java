package ar.edu.utn.frc.tup.p4.apigateway.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.env.MockEnvironment;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Guards {@code application-prod.yml}: with no environment variables, every
 * deployment-owned key must fail to resolve instead of falling back to a
 * development value, and the development-only features must be off.
 */
class ProdProfilePropertiesTest {

    /** Keys that must come from the environment in prod, and the variable behind each. */
    private static final String[][] REQUIRED = {
            {"spring.data.redis.host", "REDIS_HOST"},
            {"eureka.client.service-url.defaultZone", "EUREKA_URL"},
            {"spring.security.oauth2.resourceserver.jwt.jwk-set-uri", "JWKS_URI"},
            {"gateway.routing.allowlist", "GATEWAY_ALLOWLIST"},
    };

    @Test
    void without_environment_every_required_key_refuses_to_resolve() throws IOException {
        MockEnvironment env = prodEnvironment();

        for (String[] entry : REQUIRED) {
            assertThatThrownBy(() -> env.getProperty(entry[0]))
                    .as("%s must not resolve without %s", entry[0], entry[1])
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void the_required_keys_come_only_from_their_variables() throws IOException {
        MockEnvironment env = prodEnvironment();
        env.setProperty("REDIS_HOST", "redis");
        env.setProperty("EUREKA_URL", "http://discovery-service:8761/eureka/");
        env.setProperty("JWKS_URI", "http://users-service:8082/.well-known/jwks.json");
        env.setProperty("GATEWAY_ALLOWLIST", "users-service,course-service");

        assertThat(env.getProperty("spring.data.redis.host")).isEqualTo("redis");
        assertThat(env.getProperty("eureka.client.service-url.defaultZone"))
                .isEqualTo("http://discovery-service:8761/eureka/");
        assertThat(env.getProperty("gateway.routing.allowlist")).isEqualTo("users-service,course-service");
    }

    @Test
    void no_localhost_default_is_left_for_redis_or_eureka() throws IOException {
        MockEnvironment env = prodEnvironment();
        env.setProperty("REDIS_HOST", "redis");
        env.setProperty("EUREKA_URL", "http://discovery-service:8761/eureka/");

        assertThat(env.getProperty("spring.data.redis.host")).doesNotContain("localhost");
        assertThat(env.getProperty("eureka.client.service-url.defaultZone")).doesNotContain("localhost");
        assertThat(env.getProperty("spring.data.redis.port")).isEqualTo("6379");
    }

    @Test
    void the_api_docs_are_off_and_no_variable_turns_them_on() throws IOException {
        MockEnvironment env = prodEnvironment();
        // The base file reads OPENAPI_ENABLED; the prod values are fixed and ignore it.
        env.setProperty("OPENAPI_ENABLED", "true");

        assertThat(env.getProperty("springdoc.api-docs.enabled")).isEqualTo("false");
        assertThat(env.getProperty("springdoc.swagger-ui.enabled")).isEqualTo("false");
        // Without this Spring Boot still serves the Swagger UI webjar under /webjars/**.
        assertThat(env.getProperty("spring.web.resources.add-mappings")).isEqualTo("false");
    }

    @Test
    void the_legacy_session_fallback_stays_on_until_the_variable_turns_it_off() throws IOException {
        // users-service 2.0.0, which the server runs, writes only the legacy session:{userId} key.
        MockEnvironment env = prodEnvironment();
        assertThat(env.getProperty("gateway.session.legacy-fallback.enabled")).isEqualTo("true");

        env.setProperty("GATEWAY_SESSION_LEGACY_FALLBACK_ENABLED", "false");
        assertThat(env.getProperty("gateway.session.legacy-fallback.enabled")).isEqualTo("false");
    }

    @Test
    void variants_default_to_off_but_the_deployment_may_enable_them() throws IOException {
        MockEnvironment env = prodEnvironment();
        assertThat(env.getProperty("gateway.variants.enabled")).isEqualTo("false");

        env.setProperty("GATEWAY_VARIANTS_ENABLED", "true");
        env.setProperty("GATEWAY_VARIANTS_HINTS", "*");
        assertThat(env.getProperty("gateway.variants.enabled")).isEqualTo("true");
        assertThat(env.getProperty("gateway.variants.hints")).isEqualTo("*");
    }

    @Test
    void the_redis_password_is_optional_and_empty_by_default() throws IOException {
        MockEnvironment env = prodEnvironment();

        assertThat(env.getProperty("spring.data.redis.password")).isEmpty();
    }

    /**
     * The prod profile on top of the base file, with no environment variables:
     * MockEnvironment reads no system variables, so the result does not depend
     * on the machine running the test.
     */
    private static MockEnvironment prodEnvironment() throws IOException {
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("prod");
        YamlPropertySourceLoader loader = new YamlPropertySourceLoader();
        for (PropertySource<?> source : loader.load("prod", new ClassPathResource("application-prod.yml"))) {
            env.getPropertySources().addFirst(source);
        }
        for (PropertySource<?> source : loader.load("base", new ClassPathResource("application.yml"))) {
            env.getPropertySources().addLast(source);
        }
        return env;
    }
}
