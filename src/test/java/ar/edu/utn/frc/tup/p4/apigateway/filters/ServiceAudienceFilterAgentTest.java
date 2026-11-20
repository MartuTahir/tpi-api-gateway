package ar.edu.utn.frc.tup.p4.apigateway.filters;

import ar.edu.utn.frc.tup.p4.apigateway.support.AgentJwts;
import ar.edu.utn.frc.tup.p4.apigateway.web.ProblemWriter;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.security.oauth2.jwt.Jwt;
import reactor.core.publisher.Mono;

import java.net.URI;
import java.time.Clock;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;

/** The audience of an agent token is the gateway itself, never the routed service. */
class ServiceAudienceFilterAgentTest {

    private final ServiceAudienceFilter filter = new ServiceAudienceFilter(new ProblemWriter(Clock.systemUTC()));

    private record Outcome(boolean chained, HttpStatus status, String body) {
    }

    private Outcome run(Jwt jwt) {
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/course/course-cohorts"));
        exchange.getAttributes().put(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR,
                Route.async().id("course").predicate(ignored -> true).uri(URI.create("lb://course-service")).build());
        exchange.getAttributes().put(PrivateRouteGuard.ATTR_JWT, jwt);
        AtomicBoolean chained = new AtomicBoolean();
        filter.filter(exchange, e -> {
            chained.set(true);
            return Mono.empty();
        }).block();
        return new Outcome(chained.get(),
                exchange.getResponse().getStatusCode() == null ? null
                        : HttpStatus.valueOf(exchange.getResponse().getStatusCode().value()),
                chained.get() ? "" : exchange.getResponse().getBodyAsString().block());
    }

    @Test
    void an_agent_for_the_gateway_passes_on_any_destination() {
        assertThat(run(AgentJwts.valid("agent.read")).chained()).isTrue();
    }

    @Test
    void a_foreign_audience_is_403_invalid_audience() {
        Outcome outcome = run(AgentJwts.custom("agent.read", b -> b.claim("aud", "course-service")));

        assertThat(outcome.chained()).isFalse();
        assertThat(outcome.status()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(outcome.body()).contains("/invalid-audience");
    }

    @Test
    void a_missing_audience_is_403_invalid_audience() {
        Outcome outcome = run(AgentJwts.custom("agent.read", b -> b.claims(c -> c.remove("aud"))));

        assertThat(outcome.chained()).isFalse();
        assertThat(outcome.status()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    void an_audience_list_with_the_gateway_plus_a_service_is_rejected() {
        Outcome outcome = run(AgentJwts.custom("agent.read",
                b -> b.claim("aud", List.of("api-gateway", "course-service"))));

        assertThat(outcome.chained()).isFalse();
        assertThat(outcome.status()).isEqualTo(HttpStatus.FORBIDDEN);
    }
}
