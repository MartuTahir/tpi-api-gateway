package ar.edu.utn.frc.tup.p4.apigateway.integration;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.AssessmentTransportProperties;
import ar.edu.utn.frc.tup.p4.apigateway.constants.ErrorTypes;
import ar.edu.utn.frc.tup.p4.apigateway.loadbalancer.ServedByHeaderFilter;
import ar.edu.utn.frc.tup.p4.apigateway.routing.AssessmentTransportRoutes;
import ar.edu.utn.frc.tup.p4.apigateway.support.AbstractGatewayTest;
import ar.edu.utn.frc.tup.p4.apigateway.support.TokenFactory;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.RecordedRequest;
import okio.Buffer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

@TestPropertySource(properties = {
        "gateway.assessment-transport.git-max-concurrent=1",
        "gateway.variants.enabled=true",
        "gateway.variants.hints=ramiro"
})
class AssessmentGitTransportIT extends AbstractGatewayTest {

    private static final String GIT_PATH = "/api/practical-challenge/assessment/git";
    private static final String SERVICE_ID = "practical-challenge-service";
    private static final String CONTRACT = "assessment-v1";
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

    private String serviceToken() {
        return TokenFactory.service("assessment-client", SERVICE_ID, "assessment.git");
    }

    @Test
    void git_route_is_private_and_anonymous_requests_never_reach_the_service() throws Exception {
        client.get().uri(GIT_PATH + "/info/refs?service=git-upload-pack")
                .exchange().expectStatus().isUnauthorized();

        assertThat(DESTINATION.takeRequest(100, TimeUnit.MILLISECONDS)).isNull();
        Route git = routeLocator.getRoutes().collectList().block().stream()
                .filter(route -> AssessmentTransportRoutes.GIT_ID.equals(route.getId()))
                .findFirst().orElseThrow();
        assertThat(git.getUri().getHost()).isEqualTo(SERVICE_ID);
        assertThat(git.getOrder()).isEqualTo(-3);
        assertThat(git.getFilters()).isEmpty();
        assertThat(transportProperties.gitMaxConcurrent()).isEqualTo(1);
    }

    @Test
    void smart_http_preserves_path_query_binary_content_type_and_contract_headers() throws Exception {
        byte[] responseBytes = new byte[] {0, 1, 2, (byte) 0xFF, 10, 0, 42};
        DESTINATION.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                return new MockResponse().setResponseCode(200)
                        .setHeader("Content-Type", "application/x-git-receive-pack-result")
                        .setBody(new Buffer().write(responseBytes));
            }
        });
        byte[] requestBytes = new byte[] {0, 9, (byte) 0xFE, 0, 99, 10};
        String token = serviceToken();
        String requestId = "a1b2c3d4e5f60718";

        client.post().uri(GIT_PATH + "/git-receive-pack?service=git-receive-pack")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header("X-Assessment-Contract", CONTRACT)
                .header("X-Request-Id", requestId)
                .header("X-Forwarded-For", "198.51.100.99, 203.0.113.24")
                .contentType(MediaType.parseMediaType("application/x-git-receive-pack-request"))
                .bodyValue(requestBytes)
                .exchange()
                .expectStatus().isOk()
                .expectHeader().contentType("application/x-git-receive-pack-result")
                .expectBody(byte[].class).isEqualTo(responseBytes);

        RecordedRequest received = lastRequestToDestination();
        assertThat(received.getPath()).isEqualTo(GIT_PATH + "/git-receive-pack?service=git-receive-pack");
        assertThat(received.getBody().readByteArray()).containsExactly(requestBytes);
        assertThat(received.getHeader("Content-Type")).isEqualTo("application/x-git-receive-pack-request");
        assertThat(received.getHeader(HttpHeaders.AUTHORIZATION)).isEqualTo("Bearer " + token);
        assertThat(received.getHeader("X-Assessment-Contract")).isEqualTo(CONTRACT);
        assertThat(received.getHeader("X-Request-Id")).isEqualTo(requestId);
        assertThat(received.getHeader("X-Forwarded-For")).isEqualTo("203.0.113.24");
    }

    @Test
    void failed_git_post_is_attempted_once_and_special_route_has_no_breaker_or_retry() throws Exception {
        AtomicInteger attempts = new AtomicInteger();
        DESTINATION.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                attempts.incrementAndGet();
                return new MockResponse().setResponseCode(500).setBody("pack failed");
            }
        });

        client.post().uri(GIT_PATH + "/git-receive-pack")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + serviceToken())
                .contentType(MediaType.parseMediaType("application/x-git-receive-pack-request"))
                .bodyValue(new byte[] {0, 1, 2})
                .exchange().expectStatus().isEqualTo(500);

        lastRequestToDestination();
        assertThat(DESTINATION.takeRequest(200, TimeUnit.MILLISECONDS)).isNull();
        assertThat(attempts).hasValue(1);

        List<Route> routes = routeLocator.getRoutes().collectList().block();
        Route git = routes.stream().filter(route -> route.getId().equals(AssessmentTransportRoutes.GIT_ID))
                .findFirst().orElseThrow();
        Route ordinary = routes.stream().filter(route -> route.getId().equals("allowlist-users-service"))
                .findFirst().orElseThrow();
        assertThat(git.getFilters()).isEmpty();
        assertThat(ordinary.getFilters()).isNotEmpty();
    }

    @Test
    void upstream_http_500_503_and_413_responses_pass_through_unchanged() throws Exception {
        AtomicInteger attempts = new AtomicInteger();
        for (int status : List.of(500, 503, 413)) {
            DESTINATION.setDispatcher(new Dispatcher() {
                @Override
                public MockResponse dispatch(RecordedRequest request) {
                    attempts.incrementAndGet();
                    return new MockResponse().setResponseCode(status).setBody("downstream response");
                }
            });

            client.post().uri(GIT_PATH + "/git-receive-pack")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + serviceToken())
                    .contentType(MediaType.parseMediaType("application/x-git-receive-pack-request"))
                    .bodyValue(new byte[] {0, 1, 2})
                    .exchange().expectStatus().isEqualTo(status)
                    .expectBody(String.class).isEqualTo("downstream response");

            lastRequestToDestination();
        }

        assertThat(attempts).hasValue(3);
        assertThat(DESTINATION.takeRequest(200, TimeUnit.MILLISECONDS)).isNull();
    }

    @Test
    void git_lane_saturation_returns_service_overloaded_without_using_the_generic_bulkhead() throws Exception {
        CountDownLatch requestReachedService = new CountDownLatch(1);
        CountDownLatch releaseRequest = new CountDownLatch(1);
        DESTINATION.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) throws InterruptedException {
                if (request.getPath() != null && request.getPath().startsWith(GIT_PATH)) {
                    requestReachedService.countDown();
                    if (!releaseRequest.await(10, TimeUnit.SECONDS)) {
                        return new MockResponse().setResponseCode(500);
                    }
                }
                return new MockResponse().setResponseCode(200).setBody("ok");
            }
        });
        String token = serviceToken();
        CompletableFuture<Void> inFlight = CompletableFuture.runAsync(() ->
                client.get().uri(GIT_PATH + "/info/refs?service=git-upload-pack")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .exchange().expectStatus().isOk());

        try {
            assertThat(requestReachedService.await(10, TimeUnit.SECONDS)).isTrue();
            client.get().uri(GIT_PATH + "/info/refs?service=git-upload-pack")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                    .exchange().expectStatus().isEqualTo(503)
                    .expectHeader().exists(HttpHeaders.RETRY_AFTER)
                    .expectHeader().contentType("application/problem+json")
                    .expectBody().jsonPath("$.type").isEqualTo(ErrorTypes.SERVICE_OVERLOADED.toString())
                    .jsonPath("$.code").isEqualTo("GATEWAY_SERVICE_OVERLOADED");

            client.get().uri("/api/users/public/ping").exchange().expectStatus().isOk();
        } finally {
            releaseRequest.countDown();
        }
        inFlight.get(10, TimeUnit.SECONDS);
    }

    @Test
    void git_route_stays_stable_when_variant_routing_is_enabled() throws Exception {
        client.get().uri(GIT_PATH + "/info/refs?service=git-upload-pack")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + serviceToken())
                .header("X-Tpi-Variant", "ramiro")
                .exchange().expectStatus().isOk()
                .expectHeader().doesNotExist(ServedByHeaderFilter.SERVED_BY_HEADER);

        RecordedRequest received = lastRequestToDestination();
        assertThat(received.getPath()).startsWith(GIT_PATH + "/info/refs");
        assertThat(received.getHeader("X-Tpi-Variant")).isNull();
    }


    @Test
    void git_lane_rejects_tokens_without_the_git_scope() {
        String ingestOnly = TokenFactory.service("assessment-client", SERVICE_ID, "assessment.ingest");

        for (String token : new String[]{ingestOnly}) {
            client.get().uri(GIT_PATH + "/info/refs?service=git-upload-pack")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                    .exchange().expectStatus().isForbidden();
        }
    }

    @Test
    void an_encoded_git_segment_never_reaches_the_service() {
        String ingestOnly = TokenFactory.service("assessment-client", SERVICE_ID, "assessment.ingest");

        client.get().uri("/api/practical-challenge/assessment/%67it/info/refs?service=git-upload-pack")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + ingestOnly)
                .exchange().expectStatus().isBadRequest();
    }
}
