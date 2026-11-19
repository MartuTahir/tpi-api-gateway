package ar.edu.utn.frc.tup.p4.apigateway.filters;

import ar.edu.utn.frc.tup.p4.apigateway.config.AllowlistRouteLocator;
import ar.edu.utn.frc.tup.p4.apigateway.loadbalancer.VariantLanes;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.PrematureCloseException;
import reactor.test.StepVerifier;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Unit tests: a dead pooled connection on an idempotent request is retried
 * once inside the breaker; everything else is left alone.
 */
class StaleConnectionRetryFilterTest {

    private final StaleConnectionRetryFilter filter = new StaleConnectionRetryFilter();

    private static ServerWebExchange exchange(MockServerHttpRequest.BaseBuilder<?> request, Route route) {
        MockServerWebExchange exchange = MockServerWebExchange.from(request);
        if (route != null) {
            exchange.getAttributes().put(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR, route);
        }
        return exchange;
    }

    private static Route plainRoute() {
        return Route.async().id("r").uri("lb://course-service").predicate(e -> true).build();
    }

    private static GatewayFilterChain failingThenOk(AtomicInteger calls, Throwable first) {
        return ex -> calls.incrementAndGet() == 1 ? Mono.error(first) : Mono.empty();
    }

    @Test
    void a_get_that_hits_a_dead_pooled_connection_is_retried_once_and_succeeds() {
        AtomicInteger calls = new AtomicInteger();
        ServerWebExchange ex = exchange(MockServerHttpRequest.get("/api/courses"), plainRoute());

        StepVerifier.create(filter.filter(ex, failingThenOk(calls, PrematureCloseException.TEST_EXCEPTION)))
                .verifyComplete();

        assertThat(calls).hasValue(2);
    }

    @Test
    void the_retry_clears_the_routed_mark_so_the_routing_filter_runs_again() {
        AtomicInteger calls = new AtomicInteger();
        ServerWebExchange ex = exchange(MockServerHttpRequest.get("/api/courses"), plainRoute());
        AtomicInteger routedOnRetry = new AtomicInteger(-1);
        GatewayFilterChain routesThenFails = e -> {
            if (calls.incrementAndGet() == 1) {
                ServerWebExchangeUtils.setAlreadyRouted(e);
                return Mono.error(PrematureCloseException.TEST_EXCEPTION);
            }
            routedOnRetry.set(ServerWebExchangeUtils.isAlreadyRouted(e) ? 1 : 0);
            return Mono.empty();
        };

        StepVerifier.create(filter.filter(ex, routesThenFails)).verifyComplete();

        assertThat(routedOnRetry).as("routed mark seen by the retry").hasValue(0);
    }

    @Test
    void a_second_failure_is_propagated_so_the_breaker_still_counts_it() {
        AtomicInteger calls = new AtomicInteger();
        ServerWebExchange ex = exchange(MockServerHttpRequest.get("/api/courses"), plainRoute());
        GatewayFilterChain alwaysFails = e -> {
            calls.incrementAndGet();
            return Mono.error(PrematureCloseException.TEST_EXCEPTION);
        };

        StepVerifier.create(filter.filter(ex, alwaysFails))
                .expectError(PrematureCloseException.class)
                .verify();

        assertThat(calls).hasValue(2);
    }

    @Test
    void a_post_is_never_retried() {
        AtomicInteger calls = new AtomicInteger();
        ServerWebExchange ex = exchange(MockServerHttpRequest.post("/api/courses"), plainRoute());

        StepVerifier.create(filter.filter(ex, failingThenOk(calls, PrematureCloseException.TEST_EXCEPTION)))
                .expectError(PrematureCloseException.class)
                .verify();

        assertThat(calls).hasValue(1);
    }

    @Test
    void other_errors_are_not_retried() {
        AtomicInteger calls = new AtomicInteger();
        ServerWebExchange ex = exchange(MockServerHttpRequest.get("/api/courses"), plainRoute());

        StepVerifier.create(filter.filter(ex, failingThenOk(calls, new IOException("boom"))))
                .expectError(IOException.class)
                .verify();

        assertThat(calls).hasValue(1);
    }

    @Test
    void the_websocket_lane_and_upgrade_requests_are_not_retried() {
        Route ws = Route.async().id("ws").uri("lb://notifications-service").predicate(e -> true)
                .metadata(VariantLanes.METADATA_KEY, AllowlistRouteLocator.WS_LANE).build();
        AtomicInteger calls = new AtomicInteger();
        AtomicInteger upgradeCalls = new AtomicInteger();
        ServerWebExchange lane = exchange(MockServerHttpRequest.get("/api/notifications/chat/ws"), ws);
        ServerWebExchange upgrade = exchange(
                MockServerHttpRequest.get("/api/x").header("Upgrade", "websocket"), plainRoute());

        StepVerifier.create(filter.filter(lane, failingThenOk(calls, PrematureCloseException.TEST_EXCEPTION)))
                .expectError(PrematureCloseException.class).verify();
        StepVerifier.create(filter.filter(upgrade, failingThenOk(upgradeCalls, PrematureCloseException.TEST_EXCEPTION)))
                .expectError(PrematureCloseException.class).verify();

        assertThat(calls).hasValue(1);
        assertThat(upgradeCalls).hasValue(1);
    }

    @Test
    void the_exception_is_found_through_its_cause_chain() {
        assertThat(StaleConnectionRetryFilter.isStaleConnection(
                new RuntimeException("wrapped", PrematureCloseException.TEST_EXCEPTION))).isTrue();
        assertThat(StaleConnectionRetryFilter.isStaleConnection(new IOException("x"))).isFalse();
    }

    @Test
    void it_runs_after_the_route_filters_so_it_sits_inside_the_breaker() {
        assertThat(filter.getOrder()).isGreaterThan(BulkheadFilter.ORDER);
    }
}
