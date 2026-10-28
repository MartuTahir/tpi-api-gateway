package ar.edu.utn.frc.tup.p4.apigateway.config.properties;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class OrganizationPropertiesTest {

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
