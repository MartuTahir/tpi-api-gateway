package ar.edu.utn.frc.tup.p4.apigateway.routing;

import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;

import static org.assertj.core.api.Assertions.assertThat;

class AssessmentTransportRoutesTest {

    @Test
    void shared_profile_reader_handles_unresolved_ordinary_and_transport_routes() {
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/test"));
        assertThat(AssessmentTransportRoutes.profile(exchange)).isNull();
        exchange.getAttributes().put(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR,
                Route.async().id("ordinary").uri("http://localhost").predicate(ignored -> true).build());
        assertThat(AssessmentTransportRoutes.profile(exchange)).isNull();
        exchange.getAttributes().put(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR,
                Route.async().id("git").uri("http://localhost").predicate(ignored -> true)
                        .metadata(AssessmentTransportRoutes.METADATA_KEY, AssessmentTransportRoutes.GIT).build());
        assertThat(AssessmentTransportRoutes.profile(exchange)).isEqualTo(AssessmentTransportRoutes.GIT);
    }
}
