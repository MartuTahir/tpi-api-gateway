package ar.edu.utn.frc.tup.p4.apigateway.config.properties;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class OrganizationPropertiesTest {

    @Test
    void enables_every_segment_for_the_configured_TUP_id_by_default() {
        OrganizationProperties properties = new OrganizationProperties(null, "tup-id");

        assertThat(properties.serviceEnabled("tup-id", null, "users")).isTrue();
        assertThat(properties.serviceEnabled("tup-id", null, "practical-challenge")).isTrue();
        assertThat(properties.serviceEnabled("another-org", null, "users")).isFalse();
    }

    @Test
    void enables_only_the_configured_segments_for_an_organization_id() {
        OrganizationProperties properties = new OrganizationProperties(
                Map.of("7d4553b2-4d85-4eec-88cc-c73c203e912a", List.of("users", "course")),
                "tup-id");

        assertThat(properties.serviceEnabled(
                "7d4553b2-4d85-4eec-88cc-c73c203e912a", null, "users")).isTrue();
        assertThat(properties.serviceEnabled(
                "7d4553b2-4d85-4eec-88cc-c73c203e912a", null, "cursos")).isFalse();
    }

    @Test
    void supports_a_signed_slug_alias_when_the_token_has_one() {
        OrganizationProperties properties = new OrganizationProperties(
                Map.of("colegio-norte", List.of("course")), "tup-id");

        assertThat(properties.serviceEnabled("org-uuid", "colegio-norte", "course")).isTrue();
        assertThat(properties.serviceEnabled("org-uuid", "colegio-norte", "users")).isFalse();
    }
}
