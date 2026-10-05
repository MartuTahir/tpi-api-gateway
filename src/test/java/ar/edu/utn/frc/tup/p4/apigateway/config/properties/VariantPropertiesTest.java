package ar.edu.utn.frc.tup.p4.apigateway.config.properties;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Unit tests for the defaults and the fail-fast validation of the variant settings.
 */
class VariantPropertiesTest {

    @Test
    void the_defaults_allow_no_hint_exclude_users_service_and_give_the_lane_28_seconds() {
        VariantProperties props = new VariantProperties(true);

        assertThat(props.enabled()).isTrue();
        assertThat(props.hints()).isEmpty();
        assertThat(props.excludedServices()).containsExactly("users-service");
        assertThat(props.laneTimeout()).isEqualTo(Duration.ofSeconds(28));
    }

    @Test
    void an_empty_excluded_list_is_kept_and_not_replaced_by_the_default() {
        VariantProperties props = new VariantProperties(true, null, List.of(), List.of());

        assertThat(props.excludedServices()).isEmpty();
    }

    @Test
    void an_invalid_hint_in_the_allowlist_fails_at_startup() {
        assertThatThrownBy(() -> new VariantProperties(true, null, List.of("ramiro", "Martina"), null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Martina");
    }

    @Test
    void with_the_flag_off_a_typo_in_the_allowlist_does_not_stop_the_gateway() {
        assertThatCode(() -> new VariantProperties(false, null, List.of("Martina"), null)).doesNotThrowAnyException();
    }

    @Test
    void a_lone_star_means_any_hint_declared_by_a_registered_instance() {
        VariantProperties props = new VariantProperties(true, null, List.of("*"), null);

        assertThat(props.anyHint()).isTrue();
        assertThat(new VariantProperties(true, null, List.of("ramiro"), null).anyHint()).isFalse();
        assertThat(new VariantProperties(true).anyHint()).isFalse();
    }

    @Test
    void the_star_cannot_be_mixed_with_named_hints() {
        assertThatThrownBy(() -> new VariantProperties(true, null, List.of("*", "ramiro"), null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("*");
    }
}
