package ar.edu.utn.frc.tup.p4.apigateway.config;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.ResilienceProperties;
import ar.edu.utn.frc.tup.p4.apigateway.config.properties.VariantProperties;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Unit tests for the breaker time limits: the chat WebSocket breaker gets the
 * long deadline while every other breaker keeps the deadline it has today.
 */
class ResilienceConfigTest {

    private static final Duration WS_TIMEOUT = Duration.ofHours(1);

    private final VariantProperties variants =
            new VariantProperties(true, Duration.ofSeconds(28), List.of(), List.of());

    private static ResilienceProperties resilience(boolean wsEnabled) {
        return new ResilienceProperties(20, 50, Duration.ofSeconds(10), 3,
                Duration.ofSeconds(3), Duration.ofSeconds(30), WS_TIMEOUT, wsEnabled,
                Duration.ofSeconds(5), Duration.ofSeconds(10));
    }

    @Test
    void the_websocket_breaker_gets_the_long_timeout_and_the_others_keep_their_own() {
        ResilienceProperties props = resilience(true);

        assertThat(ResilienceConfig.timeLimitFor("notifications-service.ws", props, variants)).isEqualTo(WS_TIMEOUT);
        assertThat(ResilienceConfig.timeLimitFor("users-service", props, variants)).isEqualTo(Duration.ofSeconds(3));
        assertThat(ResilienceConfig.timeLimitFor("users-service-assets", props, variants))
                .isEqualTo(Duration.ofSeconds(30));
        assertThat(ResilienceConfig.timeLimitFor("cursos-service.variant", props, variants))
                .isEqualTo(Duration.ofSeconds(28));
    }

    @Test
    void with_the_flag_off_no_breaker_gets_the_websocket_timeout() {
        ResilienceProperties props = resilience(false);

        assertThat(ResilienceConfig.timeLimitFor("notifications-service.ws", props, variants))
                .isEqualTo(Duration.ofSeconds(3));
        assertThat(ResilienceConfig.timeLimitFor("users-service", props, variants)).isEqualTo(Duration.ofSeconds(3));
    }
}
