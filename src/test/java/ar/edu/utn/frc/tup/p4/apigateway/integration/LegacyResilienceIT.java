package ar.edu.utn.frc.tup.p4.apigateway.integration;

import ar.edu.utn.frc.tup.p4.apigateway.support.AbstractGatewayTest;
import io.github.resilience4j.timelimiter.TimeLimiterRegistry;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cloud.client.circuitbreaker.ReactiveCircuitBreakerFactory;
import org.springframework.test.context.TestPropertySource;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@TestPropertySource(properties = "GATEWAY_TIMEOUT=3s")
class LegacyResilienceIT extends AbstractGatewayTest {

    @Autowired TimeLimiterRegistry timeLimiterRegistry;
    @Autowired ReactiveCircuitBreakerFactory<?, ?> circuitBreakerFactory;

    @Test
    void legacy_three_second_limits_cut_theoretical_and_engine_responses_after_four_seconds() {
        DESTINATION.setDispatcher(new Dispatcher() {
            @Override public MockResponse dispatch(RecordedRequest req) {
                return new MockResponse().setResponseCode(200).setBody("ok")
                        .setHeadersDelay(4, TimeUnit.SECONDS);
            }
        });

        client.get().uri("/api/theoretical-challenge/public/ping")
                .exchange().expectStatus().isEqualTo(503);
        assertThat(timeLimiterRegistry.timeLimiter("theoretical-challenge-service")
                .getTimeLimiterConfig().getTimeoutDuration()).isEqualTo(Duration.ofSeconds(3));

        client.get().uri("/api/engine-challenge/public/ping")
                .exchange().expectStatus().isEqualTo(503);
        assertThat(timeLimiterRegistry.timeLimiter("engine-challenge-service")
                .getTimeLimiterConfig().getTimeoutDuration()).isEqualTo(Duration.ofSeconds(3));
    }

    @Test
    void practical_challenge_limit_does_not_inherit_the_global_gateway_timeout() {
        // The registry materialises the named config when the breaker runs;
        // reading it first would create the 1 s registry default instead.
        circuitBreakerFactory.create("practical-challenge-service")
                .run(Mono.just("ok")).block();
        assertThat(timeLimiterRegistry.timeLimiter("practical-challenge-service")
                .getTimeLimiterConfig().getTimeoutDuration()).isEqualTo(Duration.ofSeconds(28));
    }
}
