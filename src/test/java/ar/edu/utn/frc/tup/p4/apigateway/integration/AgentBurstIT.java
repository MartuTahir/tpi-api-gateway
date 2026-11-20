package ar.edu.utn.frc.tup.p4.apigateway.integration;

import ar.edu.utn.frc.tup.p4.apigateway.support.AbstractGatewayTest;
import ar.edu.utn.frc.tup.p4.apigateway.support.TokenFactory;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A burst of concurrent agent calls (an MCP client that parallelizes tool calls) against a
 * healthy, slightly slow service must all succeed. Regression for the hidden Resilience4j
 * bulkhead of the circuit-breaker starter (25 concurrent calls per breaker): calls beyond it
 * were answered with a fallback 503 and counted as breaker failures, which then opened the
 * breaker for a healthy service.
 */
class AgentBurstIT extends AbstractGatewayTest {

    private static final String PATH = "/api/course/course-cohorts/me";
    private static final int BURST = 60;

    @Autowired ReactiveStringRedisTemplate redis;
    @Autowired CircuitBreakerRegistry breakers;

    private final UUID professor = UUID.randomUUID();
    private final UUID organization = UUID.fromString(TEST_ORGANIZATION_ID);
    private final UUID patId = UUID.randomUUID();

    @BeforeEach
    void seed() {
        seedOrganizationStatus(redis, TEST_ORGANIZATION_ID, "ACTIVE");
        redis.opsForValue().set("agent:" + patId, "1791547200").block();
        breakers.circuitBreaker("course-service").reset();
    }

    @AfterEach
    void reset() {
        breakers.circuitBreaker("course-service").reset();
    }

    @Test
    void sixty_concurrent_agent_calls_to_a_healthy_service_all_succeed_and_the_breaker_stays_closed() {
        DESTINATION.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                return new MockResponse().setResponseCode(200).setBody("ok").setBodyDelay(400, TimeUnit.MILLISECONDS);
            }
        });
        String bearer = "Bearer " + TokenFactory.agent(professor, organization, patId, "agent.read", b -> { });

        // One thread per call: the common pool would serialize the burst and hide the limit.
        ExecutorService threads = Executors.newFixedThreadPool(BURST);
        List<CompletableFuture<Integer>> calls = new ArrayList<>();
        for (int i = 0; i < BURST; i++) {
            calls.add(CompletableFuture.supplyAsync(() -> client.get().uri(PATH).header("Authorization", bearer)
                    .exchange().returnResult(String.class).getStatus().value(), threads));
        }
        List<Integer> statuses = calls.stream().map(CompletableFuture::join).toList();
        threads.shutdown();

        assertThat(statuses).hasSize(BURST).allMatch(status -> status == 200);
        assertThat(breakers.circuitBreaker("course-service").getState()).isEqualTo(CircuitBreaker.State.CLOSED);
    }
}
