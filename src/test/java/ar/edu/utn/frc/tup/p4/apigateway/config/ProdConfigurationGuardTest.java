package ar.edu.utn.frc.tup.p4.apigateway.config;

import ar.edu.utn.frc.tup.p4.apigateway.support.ProdProfileEnvironment;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.MapPropertySource;
import org.springframework.mock.env.MockEnvironment;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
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
    void without_any_variable_it_refuses_and_names_every_required_key() {
        ProdConfigurationGuard guard = guardOver(ProdProfileEnvironment.load());

        assertThatThrownBy(() -> guard.postProcessBeanFactory(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContainingAll(ProdConfigurationGuard.REQUIRED_KEYS.toArray(String[]::new))
                .hasMessageContainingAll("REDIS_HOST", "JWKS_URI", "EUREKA_URL", "GATEWAY_ALLOWLIST");
    }

    @Test
    void the_guard_requires_exactly_the_keys_the_tests_know() {
        assertThat(ProdConfigurationGuard.REQUIRED_KEYS)
                .containsExactlyInAnyOrderElementsOf(
                        ProdProfileEnvironment.REQUIRED.stream()
                                .map(ProdProfileEnvironment.RequiredVariable::key).toList());
    }

    @ParameterizedTest(name = "{1}= blank fails on {0}")
    @MethodSource("ar.edu.utn.frc.tup.p4.apigateway.support.ProdProfileEnvironment#required")
    void a_variable_that_is_set_but_blank_is_refused_and_named(String key, String variable) {
        MockEnvironment env = withAllVariables(ProdProfileEnvironment.load());
        env.setProperty(variable, "  ");

        assertThatThrownBy(() -> guardOver(env).postProcessBeanFactory(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("The prod profile requires a non-blank value for: " + key
                        + ". Set the matching environment variables (see application-prod.yml);"
                        + " there are no development defaults.");
    }

    @ParameterizedTest(name = "{1} unset fails on {0}")
    @MethodSource("ar.edu.utn.frc.tup.p4.apigateway.support.ProdProfileEnvironment#required")
    void a_variable_that_is_missing_is_reported_as_unresolved_with_its_name(String key, String variable) {
        MockEnvironment without = withAllVariablesExcept(ProdProfileEnvironment.load(), variable);

        assertThatThrownBy(() -> guardOver(without).postProcessBeanFactory(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageStartingWith("Could not resolve " + key + ": ")
                .hasMessageContaining("'" + variable + "'")
                .hasMessageNotContaining("requires a non-blank value")
                .hasMessageNotContaining("switched off");
    }

    @Test
    void a_nested_placeholder_that_cannot_be_resolved_is_named_not_folded_into_missing() {
        MockEnvironment env = withAllVariables(ProdProfileEnvironment.load());
        // DISCOVERY_HOST is not set anywhere.
        env.setProperty("EUREKA_URL", "http://${DISCOVERY_HOST}:8761/eureka/");

        assertThatThrownBy(() -> guardOver(env).postProcessBeanFactory(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageStartingWith("Could not resolve eureka.client.service-url.defaultZone: ")
                .hasMessageContaining("DISCOVERY_HOST")
                .hasMessageNotContaining("requires a non-blank value");
    }

    @Test
    void an_unresolved_placeholder_never_prints_the_value_around_it() {
        MockEnvironment env = withAllVariables(ProdProfileEnvironment.load());
        // A Eureka URL with basic-auth credentials: Spring's own message would quote all of it.
        env.setProperty("EUREKA_URL", "http://eureka:s3cret@${DISCOVERY_HOST}:8761/eureka/");

        assertThatThrownBy(() -> guardOver(env).postProcessBeanFactory(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("'DISCOVERY_HOST'")
                .hasMessageNotContaining("s3cret")
                .hasMessageNotContaining("eureka:");
    }

    @Test
    void with_every_variable_set_it_lets_the_gateway_start() {
        MockEnvironment env = withAllVariables(ProdProfileEnvironment.load());

        assertThatCode(() -> guardOver(env).postProcessBeanFactory(null)).doesNotThrowAnyException();
    }

    @ParameterizedTest(name = "{0}={1} is refused")
    @CsvSource({
            "springdoc.api-docs.enabled, true",
            "springdoc.api-docs.enabled, TRUE",
            "springdoc.api-docs.enabled, 1",
            "springdoc.api-docs.enabled, yes",
            "springdoc.api-docs.enabled, on",
            // springdoc's @ConditionalOnProperty has no havingValue: only a literal false turns it
            // off, so these spellings leave the docs public.
            "springdoc.api-docs.enabled, 0",
            "springdoc.api-docs.enabled, no",
            "springdoc.api-docs.enabled, off",
            "springdoc.api-docs.enabled, OFF",
            "springdoc.swagger-ui.enabled, true",
            "springdoc.swagger-ui.enabled, on",
            "springdoc.swagger-ui.enabled, off",
            "springdoc.swagger-ui.enabled, 0",
            // SPRING_WEB_RESOURCES_ADD_MAPPINGS=true would serve the Swagger UI webjar again.
            "spring.web.resources.add-mappings, true",
            "spring.web.resources.add-mappings, 1",
            "spring.web.resources.add-mappings, yes",
            "spring.web.resources.add-mappings, on",
    })
    void an_override_that_switches_a_forbidden_switch_on_is_refused(String key, String value) {
        MockEnvironment env = withAllVariables(ProdProfileEnvironment.load());
        // An environment variable such as SPRINGDOC_API_DOCS_ENABLED outranks the profile file.
        env.getPropertySources().addFirst(new MapPropertySource("override", Map.of(key, value)));

        assertThatThrownBy(() -> guardOver(env).postProcessBeanFactory(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("The prod profile must keep these switched off: " + key
                        + ". Remove the override.");
    }

    @Test
    void an_empty_springdoc_switch_is_refused_because_the_condition_treats_it_as_on() {
        MockEnvironment env = withAllVariables(ProdProfileEnvironment.load());
        env.getPropertySources().addFirst(new MapPropertySource(
                "override", Map.of("springdoc.api-docs.enabled", "")));

        assertThatThrownBy(() -> guardOver(env).postProcessBeanFactory(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("The prod profile must keep these switched off: springdoc.api-docs.enabled."
                        + " Remove the override.");
    }

    @ParameterizedTest(name = "{0}={1} is accepted")
    @CsvSource({
            "springdoc.api-docs.enabled, false",
            "springdoc.api-docs.enabled, FALSE",
            "springdoc.swagger-ui.enabled, False",
            // Bound as a boolean, so Spring itself reads these as off.
            "spring.web.resources.add-mappings, false",
            "spring.web.resources.add-mappings, 0",
            "spring.web.resources.add-mappings, no",
            "spring.web.resources.add-mappings, off",
    })
    void a_forbidden_switch_spelled_off_is_accepted(String key, String value) {
        MockEnvironment env = withAllVariables(ProdProfileEnvironment.load());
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
    void a_switch_that_is_not_a_boolean_is_reported_without_its_value() {
        MockEnvironment env = withAllVariables(ProdProfileEnvironment.load());
        env.getPropertySources().addFirst(new MapPropertySource(
                "override", Map.of("spring.web.resources.add-mappings", "maybe-s3cret")));

        assertThatThrownBy(() -> guardOver(env).postProcessBeanFactory(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageStartingWith("Could not read spring.web.resources.add-mappings: ")
                .hasMessageNotContaining("s3cret");
    }

    @Test
    void a_springdoc_switch_with_an_unresolved_placeholder_is_reported_by_key_only() {
        MockEnvironment env = withAllVariables(ProdProfileEnvironment.load());
        env.getPropertySources().addFirst(new MapPropertySource(
                "override", Map.of("springdoc.api-docs.enabled", "s3cret-${MISSING}")));

        assertThatThrownBy(() -> guardOver(env).postProcessBeanFactory(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageStartingWith("Could not read springdoc.api-docs.enabled: ")
                .hasMessageNotContaining("s3cret");
    }

    @Test
    void every_problem_is_reported_in_one_failure() {
        MockEnvironment env = ProdProfileEnvironment.load();
        env.getPropertySources().addFirst(new MapPropertySource(
                "override", Map.of("springdoc.api-docs.enabled", "true")));

        assertThatThrownBy(() -> guardOver(env).postProcessBeanFactory(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContainingAll("spring.data.redis.host", "springdoc.api-docs.enabled");
    }

    @Test
    void variant_routing_enabled_for_every_hint_is_accepted() {
        MockEnvironment env = withAllVariables(ProdProfileEnvironment.load());
        // The deployed environment runs exactly this on purpose.
        env.setProperty("GATEWAY_VARIANTS_ENABLED", "true");
        env.setProperty("GATEWAY_VARIANTS_HINTS", "*");

        assertThatCode(() -> guardOver(env).postProcessBeanFactory(null)).doesNotThrowAnyException();
    }

    @Test
    void every_placeholder_without_default_in_the_prod_file_is_a_required_key() {
        // Drift detector: a `${VAR}` with no default in application-prod.yml says "the deployment
        // must supply this", but only REQUIRED_KEYS is checked for blank values. A key added to
        // the file and forgotten here would start with `VAR=` set but empty. The placeholder may
        // sit anywhere in the value, e.g. `http://${FOO_HOST}:8080`, which would start as
        // `http://:8080` with FOO_HOST empty.
        Pattern placeholderWithoutDefault = Pattern.compile("\\$\\{[^:}]+}");
        List<String> found = new ArrayList<>();
        List<String> uncovered = new ArrayList<>();
        for (EnumerablePropertySource<?> document : ProdProfileEnvironment.prodFile()) {
            for (String key : document.getPropertyNames()) {
                String raw = String.valueOf(document.getProperty(key));
                if (!placeholderWithoutDefault.matcher(raw).find()) {
                    continue;
                }
                found.add(key);
                if (!ProdConfigurationGuard.REQUIRED_KEYS.contains(key)) {
                    uncovered.add(key + " = " + raw);
                }
            }
        }

        assertThat(found).as("the detector must see the file's placeholders")
                .contains("spring.data.redis.host", "eureka.client.service-url.defaultZone", "gateway.routing.allowlist");
        assertThat(uncovered)
                .as("Add these keys to ProdConfigurationGuard.REQUIRED_KEYS, or give them a default"
                        + " in application-prod.yml if they are optional")
                .isEmpty();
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
        return ProdProfileEnvironment.withAllVariablesExcept(env, skipped);
    }
}
