package ar.edu.utn.frc.tup.p4.apigateway.config.properties;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OrganizationPropertiesTest {

    private static final String ORG_A = "7d4553b2-4d85-4eec-88cc-c73c203e912a";
    private static final String ORG_B = "11111111-1111-4111-8111-111111111111";
    private static final String UNLISTED = "22222222-2222-4222-8222-222222222222";

    @Test
    void without_configuration_every_organization_is_closed() {
        OrganizationProperties properties = new OrganizationProperties(null, null);

        assertThat(properties.enabledServices()).isEmpty();
        assertThat(properties.serviceEnabled(ORG_A, "users")).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"tup", "colegio-norte", "not-a-uuid", "1-1-1-1-1",
        "7d4553b2-4d85-4eec-88cc-c73c203e912"})
    void a_key_that_is_not_an_organization_uuid_fails_at_startup(String key) {
        assertThatThrownBy(() -> new OrganizationProperties(Map.of(key, List.of("*")), null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("organization UUIDs");
    }

    @Test
    void binding_rejects_a_non_uuid_key_and_accepts_a_uuid_key() {
        assertThatThrownBy(() -> bind(Map.of("gateway.organizations.enabled-services.tup[0]", "*")))
                .hasRootCauseInstanceOf(IllegalStateException.class);

        assertThat(bind(Map.of("gateway.organizations.enabled-services." + ORG_A + "[0]", "users"))
                .serviceEnabled(ORG_A, "users")).isTrue();
    }

    private static OrganizationProperties bind(Map<String, String> source) {
        return new Binder(new MapConfigurationPropertySource(source))
                .bindOrCreate("gateway.organizations", OrganizationProperties.class);
    }

    @Test
    void the_wildcard_enables_every_segment_only_for_the_listed_organization() {
        OrganizationProperties properties = new OrganizationProperties(Map.of(ORG_B, List.of("*")), null);

        assertThat(properties.serviceEnabled(ORG_B, "users")).isTrue();
        assertThat(properties.serviceEnabled(ORG_B, "practical-challenge")).isTrue();
        assertThat(properties.serviceEnabled(UNLISTED, "users")).isFalse();
    }

    @Test
    void enables_only_the_configured_segments_and_matches_the_id_case_insensitively() {
        OrganizationProperties properties = new OrganizationProperties(
                Map.of(ORG_A.toUpperCase(), List.of("users", "course")), List.of("users", "course"));

        assertThat(properties.serviceEnabled(ORG_A, "users")).isTrue();
        assertThat(properties.serviceEnabled(ORG_A, "cursos")).isFalse();
        assertThat(properties.serviceEnabled(UNLISTED, "users")).isTrue();
        assertThat(properties.serviceEnabled(UNLISTED, "llm")).isFalse();
    }

    @Test
    void an_explicit_empty_override_disables_the_default_services() {
        OrganizationProperties properties = new OrganizationProperties(
                Map.of(ORG_A, List.of()), List.of("*"));

        assertThat(properties.serviceEnabled(ORG_A, "users")).isFalse();
        assertThat(properties.serviceEnabled(UNLISTED, "users")).isTrue();
    }
}
