package ar.edu.utn.frc.tup.p4.apigateway.integration;

import ar.edu.utn.frc.tup.p4.apigateway.security.CookieOrHeaderBearerConverter;
import ar.edu.utn.frc.tup.p4.apigateway.support.AbstractGatewayTest;
import ar.edu.utn.frc.tup.p4.apigateway.support.TokenFactory;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.timelimiter.TimeLimiterRegistry;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.cloud.gateway.route.RouteDefinition;
import org.springframework.cloud.gateway.route.RouteDefinitionLocator;
import org.springframework.test.context.TestPropertySource;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@TestPropertySource(properties = {
        "gateway.bulkhead.max-concurrent-calls=1",
        "gateway.bulkhead.max-wait=0ms"
})
class ResilienceIT extends AbstractGatewayTest {

    @Autowired ReactiveStringRedisTemplate redis;
    @Autowired CircuitBreakerRegistry circuitBreakerRegistry;
    @Autowired TimeLimiterRegistry timeLimiterRegistry;
    @Autowired RouteDefinitionLocator routeDefinitionLocator;

    private String token() {
        UUID u = UUID.randomUUID();
        seedSession(redis, u, "sid-1");
        seedOrganizationStatus(redis, TEST_ORGANIZATION_ID, "ACTIVE");
        return TokenFactory.person(u, "sid-1",
                builder -> builder.claim("org_id", TEST_ORGANIZATION_ID));
    }

    /**
     * Spring caches the ApplicationContext across test classes with identical
     * config, so the "users-service" breaker is the SAME instance every other
     * IT class sees. Without this reset, a test here that deliberately opens
     * it leaves every later class (ServiceAudienceIT, AccountStateGuardIT,
     * ...) getting 503 from an open breaker that has nothing to do with them.
     */
    @AfterEach
    void resetDestinationAndBreaker() {
        DESTINATION.setDispatcher(new Dispatcher() {
            @Override public MockResponse dispatch(RecordedRequest req) {
                return new MockResponse().setResponseCode(200).setBody("ok");
            }
        });
        circuitBreakerRegistry.circuitBreaker("users-service").reset();
        circuitBreakerRegistry.circuitBreaker("users-service-assets").reset();
        circuitBreakerRegistry.circuitBreaker("cursos-service").reset();
        circuitBreakerRegistry.circuitBreaker("theoretical-challenge-service").reset();
        circuitBreakerRegistry.circuitBreaker("engine-challenge-service").reset();
    }

    @Test
    void ordinary_users_breaker_keeps_default_time_limit() {
        client.get().uri("/api/users/me").cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, token())
                .exchange().expectStatus().isOk();
        client.get().uri("/api/users/public/assets/test").exchange().expectStatus().isOk();

        assertThat(timeLimiterRegistry.timeLimiter("users-service").getTimeLimiterConfig().getTimeoutDuration())
                .isEqualTo(java.time.Duration.ofSeconds(3));
        assertThat(timeLimiterRegistry.timeLimiter("users-service-assets").getTimeLimiterConfig().getTimeoutDuration())
                .isEqualTo(java.time.Duration.ofSeconds(30));
    }

    @Test
    void assets_failures_do_not_open_the_users_breaker() {
        DESTINATION.setDispatcher(new Dispatcher() {
            @Override public MockResponse dispatch(RecordedRequest req) {
                return new MockResponse().setResponseCode(req.getPath().contains("/public/assets/") ? 500 : 200);
            }
        });
        for (int i = 0; i < 110; i++) {
            client.get().uri("/api/users/public/assets/test").exchange().expectStatus().isEqualTo(503);
        }
        assertThat(circuitBreakerRegistry.circuitBreaker("users-service-assets").getState())
                .isEqualTo(io.github.resilience4j.circuitbreaker.CircuitBreaker.State.OPEN);
        client.get().uri("/api/users/me").cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, token())
                .exchange().expectStatus().isOk();
        assertThat(circuitBreakerRegistry.circuitBreaker("users-service").getState())
                .isEqualTo(io.github.resilience4j.circuitbreaker.CircuitBreaker.State.CLOSED);
    }

    @Test
    void with_the_destination_DOWN_the_breaker_opens_and_answers_via_the_fallback() {
        DESTINATION.setDispatcher(new Dispatcher() {
            @Override public MockResponse dispatch(RecordedRequest req) {
                return new MockResponse().setResponseCode(500);
            }
        });

        String t = token();
        // Fill the breaker's window (slidingWindowSize = 20).
        for (int i = 0; i < 25; i++) {
            client.get().uri("/api/users/me").cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, t).exchange();
        }

        client.get().uri("/api/users/me").cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, t)
                .exchange().expectStatus().isEqualTo(503)
                .expectHeader().exists("Retry-After")
                .expectBody().jsonPath("$.type").value(v ->
                        org.assertj.core.api.Assertions.assertThat((String) v)
                                .endsWith("/service-unavailable"))
                .jsonPath("$.code").isEqualTo("SERVICE_UNAVAILABLE")
                .jsonPath("$.params.retryAfterSeconds").exists()
                .jsonPath("$.params.outcomeUnknown").isEqualTo(false);
    }

    @Test
    void a_write_rejected_by_an_open_breaker_is_reported_as_not_processed() {
        DESTINATION.setDispatcher(new Dispatcher() {
            @Override public MockResponse dispatch(RecordedRequest req) {
                return new MockResponse().setResponseCode(500);
            }
        });
        String t = token();
        for (int i = 0; i < 25; i++) {
            client.get().uri("/api/users/me").cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, t).exchange();
        }
        assertThat(circuitBreakerRegistry.circuitBreaker("users-service").getState())
                .isEqualTo(io.github.resilience4j.circuitbreaker.CircuitBreaker.State.OPEN);

        client.post().uri("/api/users/me").cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, t)
                .exchange().expectStatus().isEqualTo(503)
                .expectBody().jsonPath("$.params.outcomeUnknown").isEqualTo(false);
    }

    @Test
    void a_write_whose_backend_answered_5xx_is_reported_as_possibly_processed() {
        DESTINATION.setDispatcher(new Dispatcher() {
            @Override public MockResponse dispatch(RecordedRequest req) {
                return new MockResponse().setResponseCode(500);
            }
        });

        client.post().uri("/api/users/me")
                .cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, token())
                .exchange().expectStatus().isEqualTo(503)
                .expectBody().jsonPath("$.params.outcomeUnknown").isEqualTo(true);
    }

    @Test
    void every_users_service_route_including_static_jwks_has_a_route_timeout() {
        List<RouteDefinition> usersRoutes = routeDefinitionLocator.getRouteDefinitions().collectList().block().stream()
                .filter(route -> "users-service".equals(route.getUri().getHost()))
                .toList();

        assertThat(usersRoutes).extracting(RouteDefinition::getId)
                .contains("jwks", "allowlist-users-service", "allowlist-users-service-public-assets");
        for (RouteDefinition route : usersRoutes) {
            assertThat(route.getFilters().stream().filter(filter -> "RouteTimeout".equals(filter.getName())))
                    .as("route %s has a RouteTimeout", route.getId())
                    .hasSize(1);
            String expected = route.getId().endsWith("-public-assets") ? "PT30S"
                    : route.getId().equals("jwks") ? "3s" : "PT3S";
            assertThat(route.getFilters().stream().filter(filter -> "RouteTimeout".equals(filter.getName()))
                    .findFirst().orElseThrow().getArgs()).containsEntry("timeout", expected);
        }
    }

    @Test
    void a_SLOW_destination_cuts_by_timeout_before_the_client_does() {
        // DEC-42 - timeoutDuration 3 s < a browser's typical timeout. If the
        // gateway cut later, it would keep a thread busy for a response nobody
        // is going to read any more.
        DESTINATION.setDispatcher(new Dispatcher() {
            @Override public MockResponse dispatch(RecordedRequest req) {
                // setHeadersDelay, not setBodyDelay: NettyRoutingFilter commits
                // the response status as soon as headers arrive, and a committed
                // response can no longer be swapped for the fallback. Delaying
                // only the body means the client sees 200 fast and just waits
                // out the slow body - the breaker's timeout never gets a chance
                // to redirect anything. Delaying the headers keeps the response
                // uncommitted until the CircuitBreaker's TimeLimiter can act.
                return new MockResponse().setResponseCode(200).setBody("ok")
                        .setHeadersDelay(10, java.util.concurrent.TimeUnit.SECONDS);
            }
        });

        client.get().uri("/api/users/me").cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, token())
                .exchange().expectStatus().isEqualTo(503);
    }

    @Test
    void a_slow_public_asset_completes_with_original_cache_and_content_headers() {
        DESTINATION.setDispatcher(new Dispatcher() {
            @Override public MockResponse dispatch(RecordedRequest req) {
                return new MockResponse().setResponseCode(200)
                        .setHeader("Cache-Control", "public, max-age=31536000, immutable")
                        .setHeader("Content-Type", "model/gltf-binary")
                        .setHeader("Content-Length", "5")
                        .setBody("asset")
                        .setHeadersDelay(4, TimeUnit.SECONDS);
            }
        });

        client.get().uri("/api/users/public/assets/" + "a".repeat(64)).exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals("Cache-Control", "public, max-age=31536000, immutable")
                .expectHeader().valueEquals("Content-Type", "model/gltf-binary")
                .expectHeader().valueEquals("Content-Length", "5")
                .expectBody(String.class).isEqualTo("asset");
    }

    @Test
    void a_slow_non_asset_users_route_still_times_out_at_the_global_deadline() {
        DESTINATION.setDispatcher(new Dispatcher() {
            @Override public MockResponse dispatch(RecordedRequest req) {
                return new MockResponse().setResponseCode(200).setBody("ok")
                        .setHeadersDelay(4, TimeUnit.SECONDS);
            }
        });

        client.get().uri("/api/users/me").cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, token())
                .exchange().expectStatus().isEqualTo(503)
                .expectHeader().contentType("application/problem+json")
                .expectBody().jsonPath("$.type").value(v ->
                        org.assertj.core.api.Assertions.assertThat((String) v).endsWith("/service-unavailable"))
                .jsonPath("$.params.outcomeUnknown").isEqualTo(false);
        assertThat(circuitBreakerRegistry.circuitBreaker("users-service").getMetrics().getNumberOfFailedCalls())
                .isGreaterThan(0);
    }

    @Test
    void theoretical_and_engine_routes_allow_a_four_second_response_with_ten_second_limits() {
        DESTINATION.setDispatcher(new Dispatcher() {
            @Override public MockResponse dispatch(RecordedRequest req) {
                return new MockResponse().setResponseCode(200).setBody("ok")
                        .setHeadersDelay(4, TimeUnit.SECONDS);
            }
        });

        client.get().uri("/api/theoretical-challenge/public/ping")
                .cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, token())
                .exchange().expectStatus().isOk();
        assertThat(timeLimiterRegistry.timeLimiter("theoretical-challenge-service")
                .getTimeLimiterConfig().getTimeoutDuration()).isEqualTo(Duration.ofSeconds(10));

        client.get().uri("/api/engine-challenge/public/ping")
                .cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, token())
                .exchange().expectStatus().isOk();
        assertThat(timeLimiterRegistry.timeLimiter("engine-challenge-service")
                .getTimeLimiterConfig().getTimeoutDuration()).isEqualTo(Duration.ofSeconds(10));
    }

    @Test
    void the_fallback_invoked_DIRECTLY_gives_404_not_503() {
        // The fallback only exists as the breaker forward's destination. With no
        // resolved route there is no down destination to report: a direct 503
        // would allow enumerating services and pollute monitoring with false
        // outages.
        client.get().uri("/fallback/users-service")
                .exchange().expectStatus().isNotFound()
                .expectBody().jsonPath("$.type").value(v ->
                        org.assertj.core.api.Assertions.assertThat((String) v)
                                .endsWith("/route-not-found"))
                .jsonPath("$.code").isEqualTo("ROUTE_NOT_FOUND");
    }

    @Test
    void the_fallback_via_the_breaker_still_gives_503_with_ProblemDetail() {
        DESTINATION.setDispatcher(new Dispatcher() {
            @Override public MockResponse dispatch(RecordedRequest req) {
                return new MockResponse().setResponseCode(500);
            }
        });
        for (int i = 0; i < 25; i++) {
            client.get().uri("/api/users/me").cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, token()).exchange();
        }
        client.get().uri("/api/users/me").cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, token())
                .exchange().expectStatus().isEqualTo(503)
                .expectHeader().contentType("application/problem+json");
    }

    @Test
    void a_saturated_destination_does_not_consume_capacity_from_another_destination() throws Exception {
        CountDownLatch usersRequestEntered = new CountDownLatch(1);
        CountDownLatch releaseUsersRequest = new CountDownLatch(1);
        DESTINATION.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest req) throws InterruptedException {
                if (req.getPath() != null && req.getPath().startsWith("/api/users")) {
                    usersRequestEntered.countDown();
                    if (!releaseUsersRequest.await(10, TimeUnit.SECONDS)) {
                        return new MockResponse().setResponseCode(500);
                    }
                }
                return new MockResponse().setResponseCode(200).setBody("ok");
            }
        });

        String t = token();
        CompletableFuture<Void> inFlightUsersRequest = CompletableFuture.runAsync(() ->
                client.get().uri("/api/users/me")
                        .cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, t)
                        .exchange().expectStatus().isOk());

        try {
            assertThat(usersRequestEntered.await(10, TimeUnit.SECONDS))
                    .as("the first users-service request reached the destination")
                    .isTrue();

            client.get().uri("/api/users/me")
                    .cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, t)
                    .exchange().expectStatus().isEqualTo(503)
                    .expectHeader().exists("Retry-After")
                    .expectBody().jsonPath("$.type").value(type ->
                            assertThat((String) type).endsWith("/service-unavailable"));

            client.get().uri("/api/cursos/mis-cursos")
                    .cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, t)
                    .exchange().expectStatus().isOk();
        } finally {
            releaseUsersRequest.countDown();
        }

        inFlightUsersRequest.get(10, TimeUnit.SECONDS);
    }

    /**
     * DOCKER REQUIRED, not executed locally: this class extends
     * {@link AbstractGatewayTest}, whose static block starts a Redis
     * Testcontainer.
     *
     * Regression test for the audit finding "Gateway resilience couples all
     * destinations": before the fix, {@code CircuitBreaker} was a
     * default-filter with the literal {@code name: porServicio}, so every
     * route shared ONE Resilience4j breaker instance. Opening it for
     * cursos-service (down) also opened it for users-service (up), which
     * would have turned a Cursos outage into a login outage.
     */
    @Test
    void opening_ONE_destinations_breaker_does_not_affect_another() {
        // Both users-service and cursos-service resolve, in this test setup,
        // to the SAME MockWebServer (see AbstractGatewayTest's discovery
        // properties) — so the dispatcher tells them apart by path, which is
        // the same signal ServiceAudienceIT and AccountStateGuardIT rely on.
        DESTINATION.setDispatcher(new Dispatcher() {
            @Override public MockResponse dispatch(RecordedRequest req) {
                if (req.getPath() != null && req.getPath().startsWith("/api/cursos")) {
                    return new MockResponse().setResponseCode(500);
                }
                return new MockResponse().setResponseCode(200).setBody("ok");
            }
        });

        String t = token();
        // Fill ONLY cursos-service's breaker window (slidingWindowSize = 20).
        for (int i = 0; i < 25; i++) {
            client.get().uri("/api/cursos/mis-cursos")
                    .cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, t).exchange();
        }

        // cursos-service: breaker OPEN, answers via the shared fallback.
        client.get().uri("/api/cursos/mis-cursos").cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, t)
                .exchange().expectStatus().isEqualTo(503)
                .expectHeader().exists("Retry-After");

        // users-service: UNAFFECTED, still proxied normally.
        client.get().uri("/api/users/me").cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, t)
                .exchange().expectStatus().isOk();
    }
}
