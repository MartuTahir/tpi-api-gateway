package ar.edu.utn.frc.tup.p4.apigateway.integration;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.AssessmentTransportProperties;
import ar.edu.utn.frc.tup.p4.apigateway.constants.ErrorTypes;
import ar.edu.utn.frc.tup.p4.apigateway.routing.AssessmentTransportRoutes;
import ar.edu.utn.frc.tup.p4.apigateway.support.AbstractGatewayTest;
import ar.edu.utn.frc.tup.p4.apigateway.support.TokenFactory;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@TestPropertySource(properties = {
        "gateway.assessment-transport.sse-enabled=true",
        "gateway.assessment-transport.sse-path=/api/practical-challenge/assessment/ai/events/**",
        "gateway.assessment-transport.sse-max-concurrent=1",
        "gateway.assessment-transport.git-max-concurrent=1"
})
class AssessmentSseIT extends AbstractGatewayTest {

    private static final String SERVICE_ID = "practical-challenge-service";
    private static final String SSE_PATH = "/api/practical-challenge/assessment/ai/events/session-1";

    @Autowired RouteLocator routeLocator;
    @Autowired AssessmentTransportProperties transportProperties;

    @DynamicPropertySource
    public static void properties(DynamicPropertyRegistry registry) {
        AbstractGatewayTest.properties(registry);
        registry.add("spring.cloud.discovery.client.simple.instances.practical-challenge-service[0].uri",
                () -> "http://localhost:" + DESTINATION.getPort());
    }

    @AfterEach
    void restoreDestination() {
        DESTINATION.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                return new MockResponse().setResponseCode(200).setBody("ok");
            }
        });
    }

    @Test
    void enabled_sse_response_can_idle_past_twenty_five_seconds_and_has_its_own_lane() throws Exception {
        String events = "data: first\n\n";
        DESTINATION.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                if (request.getPath() != null && request.getPath().startsWith(SSE_PATH)) {
                    return new MockResponse().setResponseCode(200)
                            .setHeader("Content-Type", "text/event-stream")
                            .setBody(events).setBodyDelay(26, TimeUnit.SECONDS);
                }
                return new MockResponse().setResponseCode(200).setBody("git-ok");
            }
        });
        WebTestClient longClient = WebTestClient.bindToServer()
                .baseUrl("http://localhost:" + port)
                .responseTimeout(Duration.ofSeconds(35))
                .build();
        String token = TokenFactory.service("assessment-client", SERVICE_ID, "assessment.ai assessment.git");
        CompletableFuture<Void> sseResponse = CompletableFuture.runAsync(() ->
                longClient.get().uri(SSE_PATH)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .exchange().expectStatus().isOk()
                        .expectHeader().contentType("text/event-stream")
                        .expectBody(String.class).isEqualTo(events));

        RecordedRequest eventRequest = DESTINATION.takeRequest(10, TimeUnit.SECONDS);
        assertThat(eventRequest).isNotNull();
        assertThat(eventRequest.getPath()).isEqualTo(SSE_PATH);

        client.get().uri("/api/practical-challenge/assessment/git/info/refs?service=git-upload-pack")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .exchange().expectStatus().isOk()
                .expectBody(String.class).isEqualTo("git-ok");
        assertThat(lastRequestToDestination().getPath()).startsWith(
                "/api/practical-challenge/assessment/git/info/refs");
        sseResponse.get(35, TimeUnit.SECONDS);

        assertThat(transportProperties.sseMaxConcurrent()).isEqualTo(1);
        List<Route> routes = routeLocator.getRoutes().collectList().block();
        Route sse = routes.stream().filter(route -> route.getId().equals(AssessmentTransportRoutes.SSE_ID))
                .findFirst().orElseThrow();
        assertThat(sse.getFilters()).isEmpty();
        assertThat(routes.stream().filter(route -> route.getId().equals("allowlist-users-service"))
                .findFirst().orElseThrow().getFilters()).hasSizeGreaterThanOrEqualTo(3);
    }

    @Test
    void a_configured_sse_route_is_private_when_its_token_is_missing() throws Exception {
        client.get().uri(SSE_PATH).exchange().expectStatus().isUnauthorized();

        assertThat(DESTINATION.takeRequest(100, TimeUnit.MILLISECONDS)).isNull();
    }
}
