package ar.edu.utn.frc.tup.p4.apigateway.integration;

import ar.edu.utn.frc.tup.p4.apigateway.filters.PublicRouteGuard;
import ar.edu.utn.frc.tup.p4.apigateway.routing.PublicRouteMatcher;
import ar.edu.utn.frc.tup.p4.apigateway.support.AbstractGatewayTest;
import ar.edu.utn.frc.tup.p4.apigateway.support.TokenFactory;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import java.util.UUID;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.Ordered;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;
import reactor.core.publisher.Mono;

import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

@Import(PublicRoutePathIT.ProbeConfiguration.class)
class PublicRoutePathIT extends AbstractGatewayTest {

    @Autowired ReactiveStringRedisTemplate redis;

    private static final AtomicReference<Observation> OBSERVED = new AtomicReference<>();
    private static final PathPattern PUBLIC = new PathPatternParser()
            .parse(PublicRouteMatcher.API_PUBLIC_PATTERN);

    @ParameterizedTest
    @CsvSource({
            "/api/users/private, 401, 200",
            "/api/users/public/test, 200, 200",
            "/api/users/private/, 401, 200",
            "/api/users/public/test/, 200, 200",
            "/api/users//private, 400, 400",
            "/api/users//public/test, 400, 400",
            "/api//users/private, 400, 400",
            "/api//users/public/test, 400, 400",
            "/api/users/private%2ftest, 400, 400",
            "/api/users/public%2ftest, 400, 400",
            "/api/users/private%2Ftest, 400, 400",
            "/api/users/public%2Ftest, 400, 400",
            "/api/users/%2e%2e/private, 400, 400",
            "/api/users/public/%2e%2e/private, 400, 400",
            "/api/users/private;x=1, 400, 400",
            "/api/users/public;x=1/test, 400, 400",
            "/api/users/Private, 401, 200",
            "/api/users/Public/test, 401, 200",
            "/API/users/private, 401, 404",
            "/API/users/public/test, 401, 404",
            "/api/users/private/public/test, 401, 200",
            "/api/users/public/../private, 400, 400",
            "/api/users/%70ublic/test, 401, 200",
            "/api/users/public/test;x=1, 400, 400"
    })
    void private_routing_never_skips_authentication(String path, int expectedAnonymous,
                                                   int expectedAuthenticated) throws Exception {
        // Raw HTTP preserves every byte, including doubled slashes and dot segments.
        OBSERVED.set(null);
        int anonymousStatus = request(path, null);
        Observation anonymous = OBSERVED.get();
        OBSERVED.set(null);
        seedOrganizationStatus(redis, TEST_ORGANIZATION_ID, "ACTIVE");
        int authenticatedStatus = request(path,
                TokenFactory.service("path-client", "users-service", "users.read",
                        builder -> builder.claim("org_id", TEST_ORGANIZATION_ID)));
        Observation authenticated = OBSERVED.get();
        int closedSessionStatus = request(path, TokenFactory.person(UUID.randomUUID(), "closed-path-test"));
        assertThat(anonymousStatus).as("anonymous %s", path).isEqualTo(expectedAnonymous);
        assertThat(authenticatedStatus).as("authenticated %s", path).isEqualTo(expectedAuthenticated);
        System.out.printf("PATH_MATRIX %s | %s | %s | %d | %d | %d%n", path,
                authenticated == null ? "unresolved" : authenticated.routeId()
                        + (authenticated.routingPublic() ? "/public" : "/private"),
                authenticated == null ? "not reached" : authenticated.publicGuard(),
                anonymousStatus, authenticatedStatus, closedSessionStatus);
        if (authenticated != null) {
            if (!authenticated.routingPublic()) {
                assertThat(authenticated.publicGuard()).as("private routing for %s", path).isFalse();
                assertThat(anonymousStatus).isEqualTo(401);
                assertThat(closedSessionStatus).isEqualTo(401);
                assertThat(anonymous).isNull();
            }
            if (anonymousStatus == 200) {
                assertThat(anonymous).isNotNull();
                assertThat(anonymous.routingPublic()).isTrue();
                assertThat(anonymous.publicGuard()).isTrue();
                assertThat(closedSessionStatus).isEqualTo(200);
            }
        } else {
            assertThat(anonymousStatus).isIn(400, 401, 404);
        }
    }

    private int request(String path, String token) throws Exception {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(10000);
            String authorization = token == null ? "" : "Authorization: Bearer " + token + "\r\n";
            String request = "GET " + path + " HTTP/1.1\r\nHost: localhost:" + port + "\r\n"
                    + authorization + "Connection: close\r\n\r\n";
            socket.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
            String response = new String(socket.getInputStream().readAllBytes(), StandardCharsets.US_ASCII);
            return Integer.parseInt(response.split(" ", 3)[1]);
        }
    }

    private record Observation(String routeId, boolean publicGuard, boolean routingPublic) { }

    @TestConfiguration(proxyBeanMethods = false)
    static class ProbeConfiguration {
        @Bean
        GlobalFilter publicPathProbe() {
            return new PublicPathProbe();
        }
    }

    private static final class PublicPathProbe implements GlobalFilter, Ordered {
        @Override
        public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
            Route route = exchange.getRequiredAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
            OBSERVED.set(new Observation(route.getId(),
                    Boolean.TRUE.equals(exchange.getAttribute(PublicRouteGuard.ATTR_IS_PUBLIC)),
                    PUBLIC.matches(exchange.getRequest().getPath().pathWithinApplication())));
            return chain.filter(exchange);
        }

        @Override
        public int getOrder() {
            return 35;
        }
    }
}
