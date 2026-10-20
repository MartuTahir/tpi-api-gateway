package ar.edu.utn.frc.tup.p4.apigateway.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.env.MockEnvironment;

import java.io.IOException;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Unit test over the real {@code application-prod.yml} and
 * {@code application.yml}, no Spring context: the guard must name every
 * blank or unresolved deployment key, refuse the development switches and
 * leave variant routing alone.
 */
class ProdConfigurationGuardTest {

    @Test
    void without_any_variable_it_refuses_and_names_every_required_key() throws IOException {
        ProdConfigurationGuard guard = guardOver(prodEnvironment());

        assertThatThrownBy(() -> guard.postProcessBeanFactory(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContainingAll(ProdConfigurationGuard.REQUIRED_KEYS.toArray(String[]::new))
                .hasMessageContainingAll("REDIS_HOST", "JWKS_URI", "EUREKA_URL", "GATEWAY_ALLOWLIST");
    }

    @ParameterizedTest(name = "{1}= blank fails on {0}")
    @CsvSource({
            "spring.data.redis.host, REDIS_HOST",
            "spring.security.oauth2.resourceserver.jwt.jwk-set-uri, JWKS_URI",
            "eureka.client.service-url.defaultZone, EUREKA_URL",
            "gateway.routing.allowlist, GATEWAY_ALLOWLIST",
    })
    void a_variable_that_is_set_but_blank_is_refused_and_named(String key, String variable) throws IOException {
        MockEnvironment env = withAllVariables(prodEnvironment());
        env.setProperty(variable, "  ");

        assertThatThrownBy(() -> guardOver(env).postProcessBeanFactory(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("The prod profile requires a non-blank value for: " + key
                        + ". Set the matching environment variables (see application-prod.yml);"
                        + " there are no development defaults.");
    }

    @ParameterizedTest(name = "{1} unset fails on {0}")
    @CsvSource({
            "spring.data.redis.host, REDIS_HOST",
            "spring.security.oauth2.resourceserver.jwt.jwk-set-uri, JWKS_URI",
            "eureka.client.service-url.defaultZone, EUREKA_URL",
            "gateway.routing.allowlist, GATEWAY_ALLOWLIST",
    })
    void a_variable_that_is_missing_is_reported_as_unresolved_with_its_name(String key, String variable)
            throws IOException {
        MockEnvironment without = withAllVariablesExcept(prodEnvironment(), variable);

        assertThatThrownBy(() -> guardOver(without).postProcessBeanFactory(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageStartingWith("Could not resolve " + key + ": ")
                .hasMessageContaining("'" + variable + "'")
                .hasMessageNotContaining("requires a non-blank value")
                .hasMessageNotContaining("switched off");
    }

    @Test
    void a_nested_placeholder_that_cannot_be_resolved_is_named_not_folded_into_missing() throws IOException {
        MockEnvironment env = withAllVariables(prodEnvironment());
        // DISCOVERY_HOST is not set anywhere.
        env.setProperty("EUREKA_URL", "http://${DISCOVERY_HOST}:8761/eureka/");

        assertThatThrownBy(() -> guardOver(env).postProcessBeanFactory(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageStartingWith("Could not resolve eureka.client.service-url.defaultZone: ")
                .hasMessageContaining("DISCOVERY_HOST")
                .hasMessageNotContaining("requires a non-blank value");
    }

    @Test
    void with_every_variable_set_it_lets_the_gateway_start() throws IOException {
        MockEnvironment env = withAllVariables(prodEnvironment());

        assertThatCode(() -> guardOver(env).postProcessBeanFactory(null)).doesNotThrowAnyException();
    }

    @ParameterizedTest(name = "{0}={1} is refused")
    @CsvSource({
            "springdoc.api-docs.enabled, true",
            "springdoc.api-docs.enabled, TRUE",
            "springdoc.api-docs.enabled, 1",
            "springdoc.api-docs.enabled, yes",
            "springdoc.api-docs.enabled, on",
            "springdoc.swagger-ui.enabled, true",
            "springdoc.swagger-ui.enabled, on",
            // SPRING_WEB_RESOURCES_ADD_MAPPINGS=true would serve the Swagger UI webjar again.
            "spring.web.resources.add-mappings, true",
    })
    void an_override_that_switches_a_forbidden_switch_on_is_refused(String key, String value) throws IOException {
        MockEnvironment env = withAllVariables(prodEnvironment());
        // An environment variable such as SPRINGDOC_API_DOCS_ENABLED outranks the profile file,
        // and Spring binds every one of these spellings as true.
        env.getPropertySources().addFirst(new MapPropertySource("override", Map.of(key, value)));

        assertThatThrownBy(() -> guardOver(env).postProcessBeanFactory(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("The prod profile must keep these switched off: " + key
                        + ". Remove the override.");
    }

    @ParameterizedTest(name = "{0}={1} is accepted")
    @CsvSource({
            "springdoc.api-docs.enabled, false",
            "springdoc.api-docs.enabled, 0",
            "springdoc.api-docs.enabled, no",
            "springdoc.api-docs.enabled, off",
            "springdoc.swagger-ui.enabled, FALSE",
            "spring.web.resources.add-mappings, false",
    })
    void a_forbidden_switch_spelled_off_is_accepted(String key, String value) throws IOException {
        MockEnvironment env = withAllVariables(prodEnvironment());
        env.getPropertySources().addFirst(new MapPropertySource("override", Map.of(key, value)));

        assertThatCode(() -> guardOver(env).postProcessBeanFactory(null)).doesNotThrowAnyException();
    }

    @Test
    void an_absent_switch_counts_as_off() {
        // No profile file at all: only the required keys, so no switch is defined anywhere.
        MockEnvironment env = new MockEnvironment();
        for (String key : ProdConfigurationGuard.REQUIRED_KEYS) {
            env.setProperty(key, "set");
        }

        assertThatCode(() -> guardOver(env).postProcessBeanFactory(null)).doesNotThrowAnyException();
    }

    @Test
    void a_switch_that_is_not_a_boolean_is_reported() throws IOException {
        MockEnvironment env = withAllVariables(prodEnvironment());
        env.getPropertySources().addFirst(new MapPropertySource(
                "override", Map.of("springdoc.api-docs.enabled", "maybe")));

        assertThatThrownBy(() -> guardOver(env).postProcessBeanFactory(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageStartingWith("Could not read springdoc.api-docs.enabled: ");
    }

    @Test
    void every_problem_is_reported_in_one_failure() throws IOException {
        MockEnvironment env = prodEnvironment();
        env.getPropertySources().addFirst(new MapPropertySource(
                "override", Map.of("springdoc.api-docs.enabled", "true")));

        assertThatThrownBy(() -> guardOver(env).postProcessBeanFactory(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContainingAll("spring.data.redis.host", "springdoc.api-docs.enabled");
    }

    @Test
    void variant_routing_enabled_for_every_hint_is_accepted() throws IOException {
        MockEnvironment env = withAllVariables(prodEnvironment());
        // The deployed environment runs exactly this on purpose.
        env.setProperty("GATEWAY_VARIANTS_ENABLED", "true");
        env.setProperty("GATEWAY_VARIANTS_HINTS", "*");

        assertThatCode(() -> guardOver(env).postProcessBeanFactory(null)).doesNotThrowAnyException();
    }

    private static ProdConfigurationGuard guardOver(MockEnvironment env) {
        ProdConfigurationGuard guard = new ProdConfigurationGuard();
        guard.setEnvironment(env);
        return guard;
    }

    private static MockEnvironment withAllVariables(MockEnvironment env) {
        return withAllVariablesExcept(env, "");
    }

    private static MockEnvironment withAllVariablesExcept(MockEnvironment env, String skipped) {
        String[][] variables = {
                {"REDIS_HOST", "redis"},
                {"JWKS_URI", "http://users-service:8082/.well-known/jwks.json"},
                {"EUREKA_URL", "http://discovery-service:8761/eureka/"},
                {"GATEWAY_ALLOWLIST", "users-service,course-service"},
        };
        for (String[] variable : variables) {
            if (!variable[0].equals(skipped)) {
                env.setProperty(variable[0], variable[1]);
            }
        }
        return env;
    }

    /** Prod profile over the base file; MockEnvironment reads no system variables. */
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
