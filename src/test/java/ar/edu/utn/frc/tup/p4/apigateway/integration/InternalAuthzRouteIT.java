package ar.edu.utn.frc.tup.p4.apigateway.integration;

import ar.edu.utn.frc.tup.p4.apigateway.constants.IdentityHeaders;
import ar.edu.utn.frc.tup.p4.apigateway.security.CookieOrHeaderBearerConverter;
import ar.edu.utn.frc.tup.p4.apigateway.support.AbstractGatewayTest;
import ar.edu.utn.frc.tup.p4.apigateway.support.TokenFactory;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;

import java.net.URI;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/** Pins the gateway contract for the internal Users permissions endpoint. */
class InternalAuthzRouteIT extends AbstractGatewayTest {

    private static final String PATH = "/api/users/internal/authz/users/" + UUID.randomUUID() + "/permissions";

    @Autowired
    private ReactiveStringRedisTemplate redis;

    @Test
    void scoped_service_token_for_users_reaches_the_full_internal_path() throws InterruptedException {
        client.get().uri(PATH)
                .header("Authorization", "Bearer " + TokenFactory.service(
                        "course-service", "users-service", "users.authz.read"))
                .header(IdentityHeaders.ORGANIZATION_ID, "forged-organization")
                .exchange().expectStatus().isOk();

        RecordedRequest received = lastRequestToDestination();
        assertThat(received.getPath()).isEqualTo(PATH);
        assertThat(received.getHeader(IdentityHeaders.ORGANIZATION_ID)).isNull();
    }

    @Test
    void service_token_without_the_required_scope_is_rejected() throws InterruptedException {
        client.get().uri(PATH)
                .header("Authorization", "Bearer " + TokenFactory.service(
                        "course-service", "users-service", "users.profile.read"))
                .exchange().expectStatus().isForbidden()
                .expectHeader().contentType("application/problem+json")
                .expectBody().jsonPath("$.type").value(value ->
                        assertThat((String) value).endsWith("/access-denied"));

        assertNoDestinationRequest();
    }

    @Test
    void an_encoded_authz_segment_cannot_bypass_the_required_scope() throws InterruptedException {
        String encodedPath = PATH.replace("/authz/", "/%61uthz/");
        client.get().uri(URI.create("http://localhost:" + port + encodedPath))
                .header("Authorization", "Bearer " + TokenFactory.service(
                        "course-service", "users-service", "users.profile.read"))
                .exchange().expectStatus().isForbidden()
                .expectBody().jsonPath("$.type").value(value ->
                        assertThat((String) value).endsWith("/access-denied"));

        assertNoDestinationRequest();
    }

    @Test
    void a_person_session_is_not_an_internal_authz_caller() throws InterruptedException {
        UUID userId = UUID.randomUUID();
        seedSession(redis, userId, "sid-authz");

        client.get().uri(PATH)
                .cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE,
                        TokenFactory.person(userId, "sid-authz"))
                .exchange().expectStatus().isForbidden();

        assertNoDestinationRequest();
    }

    @Test
    void service_token_for_another_audience_is_rejected_before_the_scope_guard()
            throws InterruptedException {
        client.get().uri(PATH)
                .header("Authorization", "Bearer " + TokenFactory.service(
                        "course-service", "course-service", "users.authz.read"))
                .exchange().expectStatus().isForbidden()
                .expectBody().jsonPath("$.type").value(value ->
                        assertThat((String) value).endsWith("/invalid-audience"));

        assertNoDestinationRequest();
    }

    @Test
    void service_token_in_a_cookie_is_rejected() throws InterruptedException {
        client.get().uri(PATH)
                .cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE,
                        TokenFactory.service("course-service", "users-service", "users.authz.read"))
                .exchange().expectStatus().isUnauthorized();

        assertNoDestinationRequest();
    }

    private void assertNoDestinationRequest() throws InterruptedException {
        assertThat(DESTINATION.takeRequest(250, TimeUnit.MILLISECONDS)).isNull();
    }
}
