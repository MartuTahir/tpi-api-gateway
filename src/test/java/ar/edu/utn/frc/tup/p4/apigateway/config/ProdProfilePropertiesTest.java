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

    @Test
    void without_environment_every_required_key_refuses_to_resolve() {
        MockEnvironment env = ProdProfileEnvironment.load();

        // A development default such as ${REDIS_HOST:localhost} would resolve here instead.
        for (ProdProfileEnvironment.RequiredVariable entry : ProdProfileEnvironment.REQUIRED) {
            assertThatThrownBy(() -> env.getProperty(entry.key()))
                    .as("%s must not resolve without %s", entry.key(), entry.variable())
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void the_required_keys_come_only_from_their_variables() {
        MockEnvironment env = ProdProfileEnvironment.withAllVariablesExcept(ProdProfileEnvironment.load(), "");

        for (ProdProfileEnvironment.RequiredVariable entry : ProdProfileEnvironment.REQUIRED) {
            assertThat(env.getProperty(entry.key()))
                    .as("%s is filled by %s", entry.key(), entry.variable())
                    .isEqualTo(entry.sample());
        }
    }

    @Test
    void the_redis_port_keeps_its_default() {
        MockEnvironment env = ProdProfileEnvironment.load();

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
