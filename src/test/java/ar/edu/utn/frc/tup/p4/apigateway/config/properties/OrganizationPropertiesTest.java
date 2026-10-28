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

    @Test
    void a_missing_TUP_organization_id_fails_with_a_clear_message() {
        assertThatThrownBy(() -> new OrganizationProperties(null, null, null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("GATEWAY_TUP_ORGANIZATION_ID");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   "})
    void a_blank_TUP_organization_id_fails_with_a_clear_message(String blank) {
        assertThatThrownBy(() -> new OrganizationProperties(null, null, blank))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("GATEWAY_TUP_ORGANIZATION_ID");
    }

    @Test
    void binding_without_the_property_or_with_a_blank_one_fails_and_a_configured_one_binds() {
        assertThatThrownBy(() -> bind(Map.of("gateway.organizations.default-enabled-services[0]", "users")))
                .hasRootCauseMessage("gateway.organizations.tup-organization-id is required: set "
                        + "GATEWAY_TUP_ORGANIZATION_ID to the id of the seeded TUP organization");
        assertThatThrownBy(() -> bind(Map.of("gateway.organizations.tup-organization-id", "")))
                .hasRootCauseInstanceOf(IllegalStateException.class);

        assertThat(bind(Map.of("gateway.organizations.tup-organization-id",
                "11111111-1111-1111-1111-111111111111")).tupOrganizationId())
                .isEqualTo("11111111-1111-1111-1111-111111111111");
    }

    private static OrganizationProperties bind(Map<String, String> source) {
        return new Binder(new MapConfigurationPropertySource(source))
                .bindOrCreate("gateway.organizations", OrganizationProperties.class);
    }

    @Test
    void a_configured_TUP_organization_id_is_trimmed_and_kept() {
        OrganizationProperties properties = new OrganizationProperties(null, null, " tup-id ");

        assertThat(properties.tupOrganizationId()).isEqualTo("tup-id");
    }

    @Test
    void enables_every_segment_for_TUP_and_closes_unlisted_organizations_by_default() {
        OrganizationProperties properties = new OrganizationProperties(null, null, "tup-id");

        assertThat(properties.serviceEnabled("tup-id", null, "users")).isTrue();
        assertThat(properties.serviceEnabled("tup-id", null, "practical-challenge")).isTrue();
        assertThat(properties.serviceEnabled("another-org", null, "users")).isFalse();
    }

    @Test
    void enables_only_the_configured_segments_for_an_organization_id() {
        OrganizationProperties properties = new OrganizationProperties(
                Map.of("7d4553b2-4d85-4eec-88cc-c73c203e912a", List.of("users", "course")),
                List.of("*"),
                "tup-id");

        assertThat(properties.serviceEnabled(
                "7d4553b2-4d85-4eec-88cc-c73c203e912a", null, "users")).isTrue();
        assertThat(properties.serviceEnabled(
                "7d4553b2-4d85-4eec-88cc-c73c203e912a", null, "cursos")).isFalse();
        assertThat(properties.serviceEnabled("another-org", null, "users")).isTrue();
    }

    @Test
    void supports_a_signed_slug_alias_when_the_token_has_one() {
        OrganizationProperties properties = new OrganizationProperties(
                Map.of("colegio-norte", List.of("course")), List.of(), "tup-id");

        assertThat(properties.serviceEnabled("org-uuid", "colegio-norte", "course")).isTrue();
        assertThat(properties.serviceEnabled("org-uuid", "colegio-norte", "users")).isFalse();
        assertThat(properties.serviceEnabled("another-org", null, "course")).isFalse();
    }

    @Test
    void an_explicit_empty_override_disables_the_default_services() {
        OrganizationProperties properties = new OrganizationProperties(
                Map.of("restricted-org", List.of()), List.of("*"), "tup-id");

        assertThat(properties.serviceEnabled("restricted-org", null, "users")).isFalse();
        assertThat(properties.serviceEnabled("another-org", null, "users")).isTrue();
    }
}
