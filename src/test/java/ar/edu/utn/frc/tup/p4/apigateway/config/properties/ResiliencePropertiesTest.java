package ar.edu.utn.frc.tup.p4.apigateway.config.properties;

import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ResiliencePropertiesTest {

    @Test
    void assets_timeout_must_not_be_null() {
        ResilienceProperties properties = new ResilienceProperties(20, 50, Duration.ofSeconds(10), 3,
                Duration.ofSeconds(3), null, Duration.ofHours(1), false,
                Duration.ofSeconds(5), Duration.ofSeconds(10));

        try (var validatorFactory = Validation.buildDefaultValidatorFactory()) {
            assertThat(validatorFactory.getValidator().validate(properties))
                    .anySatisfy(violation -> assertThat(violation.getPropertyPath().toString())
                            .isEqualTo("assetsTimeout"));
        }
    }

    @Test
    void assets_timeout_cannot_be_shorter_than_the_default_timeout() {
        assertThatThrownBy(() -> new ResilienceProperties(20, 50, Duration.ofSeconds(10), 3,
                Duration.ofSeconds(4), Duration.ofSeconds(3), Duration.ofHours(1), false,
                Duration.ofSeconds(5), Duration.ofSeconds(10)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("gateway.resilience.assets-timeout")
                .hasMessageContaining("gateway.resilience.time-limiter-timeout");
    }
}
