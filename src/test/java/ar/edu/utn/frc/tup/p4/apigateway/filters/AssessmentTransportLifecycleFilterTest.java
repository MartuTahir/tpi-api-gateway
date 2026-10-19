package ar.edu.utn.frc.tup.p4.apigateway.filters;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.AssessmentTransportProperties;
import ar.edu.utn.frc.tup.p4.apigateway.routing.AssessmentTransportRoutes;
import ar.edu.utn.frc.tup.p4.apigateway.web.ProblemWriter;
import io.netty.channel.ConnectTimeoutException;
import io.netty.handler.timeout.ReadTimeoutException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.NotFoundException;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.PrematureCloseException;
import reactor.test.StepVerifier;

import java.net.ConnectException;
import java.net.UnknownHostException;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class AssessmentTransportLifecycleFilterTest {

    private final AssessmentTransportLifecycleFilter filter = new AssessmentTransportLifecycleFilter(
            new AssessmentTransportProperties(1, Duration.ofSeconds(300), Duration.ofMillis(20),
                    Duration.ofSeconds(5), true, "/api/practical-challenge/assessment/ai/**", 1,
                    Duration.ofMillis(20), Duration.ofMillis(20), Duration.ofSeconds(5),
                    Duration.ofSeconds(5), Duration.ofSeconds(10), Duration.ofSeconds(300), Duration.ofSeconds(300)),
            new ProblemWriter(Clock.systemUTC()));

    @ParameterizedTest
    @MethodSource("upstreamFailures")
    void real_upstream_failures_map_to_503_with_retry_after(Throwable failure) {
        var exchange = exchange();
        filter.filter(exchange, ignored -> Mono.error(new IllegalStateException(failure))).block();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(exchange.getResponse().getHeaders().getFirst("Retry-After")).isEqualTo("10");
        assertThat(exchange.getResponse().getBodyAsString().block()).contains("gateway-upstream-unavailable")
                .contains("\"code\":\"GATEWAY_UPSTREAM_UNAVAILABLE\"")
                .contains("\"retry_after_seconds\":10");
    }

    static Stream<Throwable> upstreamFailures() throws ReflectiveOperationException {
        return Stream.of(new ConnectException(), new UnknownHostException(), new ConnectTimeoutException(),
                ReadTimeoutException.INSTANCE, poolAcquireTimeout(),
                PrematureCloseException.TEST_EXCEPTION, new NotFoundException("No instance"));
    }

    private static Throwable poolAcquireTimeout() throws ReflectiveOperationException {
        // Instantiate the dependency's real exception, without exhausting a live pool.
        return (Throwable) Class.forName("reactor.netty.internal.shaded.reactor.pool.PoolAcquireTimeoutException")
                .getConstructor(Duration.class).newInstance(Duration.ofSeconds(1));
    }

    @Test
    void header_deadline_keeps_the_gateway_504_mapping() {
        var failure = new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT, "Response took too long",
                new TimeoutException());
        StepVerifier.create(filter.filter(exchange(), ignored -> Mono.error(failure)))
                .expectErrorSatisfies(error -> assertThat(error).isSameAs(failure)).verify();
    }

    @Test
    void arbitrary_timeout_is_not_reported_as_an_upstream_outage() {
        var failure = new TimeoutException();
        StepVerifier.create(filter.filter(exchange(), ignored -> Mono.error(failure)))
                .expectErrorSatisfies(error -> assertThat(error).isSameAs(failure)).verify();
    }

    @Test
    void idle_deadline_is_a_gateway_timeout_instead_of_an_upstream_outage() {
        StepVerifier.create(filter.filter(exchange(), current -> current.getResponse().writeWith(Flux.never())))
                .expectErrorSatisfies(this::assertGatewayTimeout).verify();
    }

    @Test
    void total_deadline_also_covers_waiting_for_headers() {
        StepVerifier.withVirtualTime(() -> filter.filter(exchange(), ignored -> Mono.never()))
                .thenAwait(Duration.ofSeconds(300))
                .expectErrorSatisfies(this::assertGatewayTimeout).verify();
    }

    private void assertGatewayTimeout(Throwable failure) {
        assertThat(failure).isInstanceOf(ResponseStatusException.class);
        assertThat(((ResponseStatusException) failure).getStatusCode()).isEqualTo(HttpStatus.GATEWAY_TIMEOUT);
    }

    private MockServerWebExchange exchange() {
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/practical-challenge/assessment/git/test"));
        exchange.getAttributes().put(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR,
                Route.async().id("git").uri("http://localhost").predicate(ignored -> true)
                        .metadata(AssessmentTransportRoutes.METADATA_KEY, AssessmentTransportRoutes.GIT).build());
        return exchange;
    }
}
