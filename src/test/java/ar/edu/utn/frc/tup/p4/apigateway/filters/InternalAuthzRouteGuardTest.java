package ar.edu.utn.frc.tup.p4.apigateway.filters;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.URI;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;

/** Pins internal Users route matching to Spring Gateway's decoded path semantics. */
class InternalAuthzRouteGuardTest {

    private final InternalAuthzRouteGuard guard = new InternalAuthzRouteGuard();

    @ParameterizedTest
    @CsvSource({
            "/api/users/internal/authz/users/1/permissions, true",
            "/api/users/internal/%61uthz/users/1/permissions, true",
            "/api/users/internal/authz;version=1/users/1/permissions, true",
            "/api/users/internal/authz/../users/1/permissions, true",
            "/api/users/internal/authz/%2e%2e/users/1/permissions, true",
            "/api/users/internal/%2561uthz/users/1/permissions, false",
            "/api/users/internal/Authz/users/1/permissions, false"
    })
    void guard_matches_the_decoded_route_not_the_raw_spelling(String path, boolean denied) {
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.method(HttpMethod.GET, URI.create(path)).build());
        AtomicBoolean chained = new AtomicBoolean();
        GatewayFilterChain chain = ignored -> {
            chained.set(true);
            return Mono.empty();
        };

        guard.filter(exchange, chain).block();

        assertThat(chained.get()).isEqualTo(!denied);
        if (denied) {
            assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        }
    }
}
