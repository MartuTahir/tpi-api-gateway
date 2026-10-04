package ar.edu.utn.frc.tup.p4.apigateway.loadbalancer;

import org.junit.jupiter.api.Test;
import org.springframework.cloud.client.DefaultServiceInstance;
import org.springframework.cloud.client.loadbalancer.DefaultResponse;
import org.springframework.cloud.gateway.filter.ReactiveLoadBalancerClientFilter;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;

import reactor.core.publisher.Mono;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.cloud.gateway.support.ServerWebExchangeUtils.GATEWAY_LOADBALANCER_RESPONSE_ATTR;

/**
 * Unit tests for the {@code X-Tpi-Served-By} response header.
 */
class ServedByHeaderFilterTest {

    private final ServedByHeaderFilter filter = new ServedByHeaderFilter();

    @Test
    void writes_the_instance_id_of_the_load_balancer_response() {
        ServerWebExchange exchange = exchangeWithResponse();

        filter.filter(exchange, ex -> Mono.empty()).block();

        assertThat(exchange.getResponse().getHeaders().getFirst(ServedByHeaderFilter.SERVED_BY_HEADER))
                .isEqualTo("users-stable");
    }

    @Test
    void writes_nothing_when_no_instance_was_chosen() {
        ServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/users/public/ping").build());

        filter.filter(exchange, ex -> Mono.empty()).block();

        assertThat(exchange.getResponse().getHeaders().getFirst(ServedByHeaderFilter.SERVED_BY_HEADER))
                .isNull();
    }

    @Test
    void writes_nothing_on_a_hint_free_request_even_when_an_instance_was_chosen() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/users/public/ping").build());
        DefaultServiceInstance instance =
                new DefaultServiceInstance("users-stable", "users-service", "localhost", 9000, false, Map.of());
        exchange.getAttributes().put(GATEWAY_LOADBALANCER_RESPONSE_ATTR, new DefaultResponse(instance));

        filter.filter(exchange, ex -> Mono.empty()).block();

        assertThat(exchange.getResponse().getHeaders().getFirst(ServedByHeaderFilter.SERVED_BY_HEADER)).isNull();
    }

    @Test
    void runs_right_after_the_load_balancer_filter() {
        assertThat(filter.getOrder())
                .isEqualTo(ReactiveLoadBalancerClientFilter.LOAD_BALANCER_CLIENT_FILTER_ORDER + 1);
    }

    private static ServerWebExchange exchangeWithResponse() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/users/public/ping").header("X-Tpi-Variant", "ramiro").build());
        DefaultServiceInstance instance =
                new DefaultServiceInstance("users-stable", "users-service", "localhost", 9000, false, Map.of());
        exchange.getAttributes().put(GATEWAY_LOADBALANCER_RESPONSE_ATTR, new DefaultResponse(instance));
        return exchange;
    }

}
