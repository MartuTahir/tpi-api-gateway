package ar.edu.utn.frc.tup.p4.apigateway.config;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.ResilienceProperties;
import ar.edu.utn.frc.tup.p4.apigateway.config.properties.VariantProperties;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.timelimiter.TimeLimiterConfig;
import org.springframework.cloud.circuitbreaker.resilience4j.ReactiveResilience4JCircuitBreakerFactory;
import org.springframework.cloud.circuitbreaker.resilience4j.Resilience4JConfigBuilder;
import org.springframework.cloud.client.circuitbreaker.Customizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

/**
 * DEC-42: default circuit-breaker and time-limiter settings.
 * Conservative thresholds first; calibrate after load tests using metrics.
 */
// Calibration is a later adjustment, not a prerequisite: a system with
// conservative thresholds is loosened by looking at metrics, while one with
// no limits has nowhere to start measuring. After the first load test, watch
// the 429 rate on legitimate traffic (if > 0, loosen) and the breaker's open
// rate (if it opens with nothing actually down, raise slidingWindowSize).
@Configuration
public class ResilienceConfig {

    /**
     * Applies the default Resilience4j breaker and time-limiter configuration.
     * Subclasses that override must keep the time limiter below client timeouts.
     *
     * @param props resilience thresholds from configuration
     * @param variants variant routing settings, for the lane time limit
     * @return customizer for the reactive circuit-breaker factory
     */
    @Bean
    Customizer<ReactiveResilience4JCircuitBreakerFactory> defaults(ResilienceProperties props,
                                                                   VariantProperties variants) {
        return factory -> factory.configureDefault(id -> {
            Duration timeout = timeLimitFor(id, props, variants);
            return new Resilience4JConfigBuilder(id)
                    .circuitBreakerConfig(CircuitBreakerConfig.custom()
                            .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                            .slidingWindowSize(props.breakerSlidingWindowSize())
                            // ~1 s of traffic at 120 concurrent users with the default
                            .failureRateThreshold(props.breakerFailureRateThreshold())
                            .waitDurationInOpenState(props.breakerWaitOpen())
                            .permittedNumberOfCallsInHalfOpenState(props.breakerHalfOpenCalls())
                            .build())
                    .timeLimiterConfig(TimeLimiterConfig.custom()
                            // SMALLER than the client's timeout: if the browser
                            // gives up at 5 s and the gateway at 10 s, the user
                            // sees a generic error and the gateway occupies a
                            // thread in vain.
                            .timeoutDuration(timeout)
                            .build())
                    .build();
        });
    }

    /**
     * Returns the time limit of a breaker: the chat WebSocket lane gets its
     * own long deadline, the variant and assets lanes keep theirs, and every
     * other breaker keeps the default.
     *
     * @param id circuit-breaker id
     * @param props resilience thresholds from configuration
     * @param variants variant routing settings, for the lane time limit
     * @return the time limit for that breaker
     */
    static Duration timeLimitFor(String id, ResilienceProperties props, VariantProperties variants) {
        if (props.wsRouteEnabled() && id.endsWith(AllowlistRouteLocator.WS_BREAKER_SUFFIX)) {
            return props.wsTimeout();
        }
        if (id.endsWith(AllowlistRouteLocator.VARIANT_BREAKER_SUFFIX)) {
            return variants.laneTimeout();
        }
        if (AllowlistRouteLocator.USERS_ASSETS_BREAKER.equals(id)) {
            return props.assetsTimeout();
        }
        return props.timeLimiterTimeout();
    }
}
