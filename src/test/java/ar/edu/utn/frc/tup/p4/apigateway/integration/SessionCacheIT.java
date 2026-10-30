package ar.edu.utn.frc.tup.p4.apigateway.integration;

import ar.edu.utn.frc.tup.p4.apigateway.security.CookieOrHeaderBearerConverter;
import ar.edu.utn.frc.tup.p4.apigateway.support.AbstractGatewayTest;
import ar.edu.utn.frc.tup.p4.apigateway.support.TokenFactory;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.RecordedRequest;
import okhttp3.mockwebserver.SocketPolicy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;

import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Admission must never reuse a positive decision across requests. Pausing the
 * ephemeral Redis container preserves its port for the shared Spring context.
 */
class SessionCacheIT extends AbstractGatewayTest {

    @Autowired ReactiveStringRedisTemplate redis;

    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    void with_Redis_down_the_next_request_is_unverifiable() throws Exception {
        UUID user = UUID.randomUUID();
        seedSession(redis, user, "sid-1");
        String token = TokenFactory.person(user, "sid-1");

        // A prior positive decision must not mask an authority outage.
        client.get().uri("/api/users/me")
                .cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, token)
                .exchange().expectStatus().isOk();

        var docker = REDIS.getDockerClient();
        docker.pauseContainerCmd(REDIS.getContainerId()).exec();
        try {
            client.get().uri("/api/users/me")
                    .cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, token)
                    .exchange()
                    .expectStatus().isEqualTo(503)
                    .expectHeader().exists("Retry-After");
        } finally {
            docker.unpauseContainerCmd(REDIS.getContainerId()).exec();
        }
    }

    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    void a_logout_is_noticed_on_the_next_request() throws Exception {
        UUID user = UUID.randomUUID();
        seedSession(redis, user, "sid-1");
        String token = TokenFactory.person(user, "sid-1");

        client.get().uri("/api/users/me")
                .cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, token)
                .exchange().expectStatus().isOk();

        // Logout: users-service deletes the key. Redis stays alive.
        clearSession(redis, user, "sid-1");

        client.get().uri("/api/users/me")
                .cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, token)
                .exchange()
                .expectStatus().isUnauthorized();
    }

    @Test
    void the_internal_admission_protocol_is_not_a_public_route() {
        UUID user = UUID.randomUUID();
        seedSession(redis, user, "sid-private");
        client.get().uri("/internal/session-admission/v1/" + user + "/sid-private")
                .cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, TokenFactory.person(user, "sid-private"))
                .exchange().expectStatus().isNotFound();
    }

    @Test
    void invalidAuthorityResponsesReachTheRealProblemWriterFailClosed() {
        UUID user = UUID.randomUUID();
        String token = TokenFactory.person(user, "sid-protocol");
        Dispatcher previous = ADMISSION.getDispatcher();
        try {
            for (int status : new int[]{201, 204, 301, 302, 307, 308, 400, 401, 403, 404, 500, 503}) {
                authorityResponse(new MockResponse().setResponseCode(status).setHeader("Content-Type", "application/json")
                        .setHeader("Location", "/redirected").setBody("{\"version\":1,\"active\":true}"));
                client.get().uri("/api/users/me").cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, token)
                        .exchange().expectStatus().isEqualTo(503).expectHeader().exists("Retry-After")
                        .expectHeader().contentTypeCompatibleWith("application/problem+json");
            }
            authorityResponse(new MockResponse().setHeader("Content-Type", "application/json")
                    .setBody("{\"version\":1,\"active\":false}"));
            client.get().uri("/api/users/me").cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, token)
                    .exchange().expectStatus().isUnauthorized();
            authorityResponse(new MockResponse().setHeader("Content-Type", "application/json")
                    .setBody("{\"version\":1,\"active\":true}"));
            client.get().uri("/api/users/me").cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, token)
                    .exchange().expectStatus().isOk();
            authorityResponse(new MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE));
            client.get().uri("/api/users/me").cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, token)
                    .exchange().expectStatus().isEqualTo(503).expectHeader().exists("Retry-After");
        } finally {
            ADMISSION.setDispatcher(previous);
        }
    }

    private void authorityResponse(MockResponse response) {
        ADMISSION.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                return response.clone();
            }
        });
    }
}
