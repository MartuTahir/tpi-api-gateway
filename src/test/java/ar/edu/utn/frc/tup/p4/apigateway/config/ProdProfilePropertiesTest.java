package ar.edu.utn.frc.tup.p4.apigateway.config;

import ar.edu.utn.frc.tup.p4.apigateway.support.ProdProfileEnvironment;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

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
    void without_environment_every_required_key_refuses_to_resolve() {
        MockEnvironment env = ProdProfileEnvironment.load();

        for (String[] entry : REQUIRED) {
            assertThatThrownBy(() -> env.getProperty(entry[0]))
                    .as("%s must not resolve without %s", entry[0], entry[1])
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void the_required_keys_come_only_from_their_variables() {
        MockEnvironment env = ProdProfileEnvironment.load();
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
    void no_localhost_default_is_left_for_redis_or_eureka() {
        MockEnvironment env = ProdProfileEnvironment.load();
        env.setProperty("REDIS_HOST", "redis");
        env.setProperty("EUREKA_URL", "http://discovery-service:8761/eureka/");

        assertThat(env.getProperty("spring.data.redis.host")).doesNotContain("localhost");
        assertThat(env.getProperty("eureka.client.service-url.defaultZone")).doesNotContain("localhost");
        assertThat(env.getProperty("spring.data.redis.port")).isEqualTo("6379");
    }

    @Test
    void the_api_docs_are_off_and_no_variable_turns_them_on() {
        MockEnvironment env = ProdProfileEnvironment.load();
        // The base file reads OPENAPI_ENABLED; the prod values are fixed and ignore it.
        env.setProperty("OPENAPI_ENABLED", "true");

        assertThat(env.getProperty("springdoc.api-docs.enabled")).isEqualTo("false");
        assertThat(env.getProperty("springdoc.swagger-ui.enabled")).isEqualTo("false");
        // Without this Spring Boot still serves the Swagger UI webjar under /webjars/**.
        assertThat(env.getProperty("spring.web.resources.add-mappings")).isEqualTo("false");
    }

    @Test
    void the_legacy_session_fallback_stays_on_until_the_variable_turns_it_off() {
        // users-service 2.0.0, which the server runs, writes only the legacy session:{userId} key.
        MockEnvironment env = ProdProfileEnvironment.load();
        assertThat(env.getProperty("gateway.session.legacy-fallback.enabled")).isEqualTo("true");

        env.setProperty("GATEWAY_SESSION_LEGACY_FALLBACK_ENABLED", "false");
        assertThat(env.getProperty("gateway.session.legacy-fallback.enabled")).isEqualTo("false");
    }

    @Test
    void variants_default_to_off_but_the_deployment_may_enable_them() {
        MockEnvironment env = ProdProfileEnvironment.load();
        assertThat(env.getProperty("gateway.variants.enabled")).isEqualTo("false");

        env.setProperty("GATEWAY_VARIANTS_ENABLED", "true");
        env.setProperty("GATEWAY_VARIANTS_HINTS", "*");
        assertThat(env.getProperty("gateway.variants.enabled")).isEqualTo("true");
        assertThat(env.getProperty("gateway.variants.hints")).isEqualTo("*");
    }

    @Test
    void the_redis_password_is_optional_and_empty_by_default() {
        MockEnvironment env = ProdProfileEnvironment.load();

        assertThat(env.getProperty("spring.data.redis.password")).isEmpty();
    }
}
