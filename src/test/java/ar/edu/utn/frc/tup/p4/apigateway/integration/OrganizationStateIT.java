package ar.edu.utn.frc.tup.p4.apigateway.integration;

import ar.edu.utn.frc.tup.p4.apigateway.security.CookieOrHeaderBearerConverter;
import ar.edu.utn.frc.tup.p4.apigateway.support.AbstractGatewayTest;
import ar.edu.utn.frc.tup.p4.apigateway.support.TokenFactory;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/** Verifies fail-closed live organization state checks through the real pipeline. */
class OrganizationStateIT extends AbstractGatewayTest {

    @Autowired
    private ReactiveStringRedisTemplate redis;

    @Test
    void a_suspended_organization_is_rejected_with_401() throws InterruptedException {
        WebTestClient.ResponseSpec response = requestForOrganization("SUSPENDED");

        response.expectStatus().isUnauthorized()
                .expectBody().jsonPath("$.type").value(value ->
                        assertThat((String) value).endsWith("/session-closed"));
        assertNoDestinationRequest();
    }

    @Test
    void an_organization_without_a_status_key_fails_closed_with_retry_after()
            throws InterruptedException {
        requestForOrganization(null).expectStatus().isEqualTo(503)
                .expectHeader().valueEquals("Retry-After", "5")
                .expectBody().jsonPath("$.type").value(value ->
                        assertThat((String) value).endsWith("/service-unavailable"));

        assertNoDestinationRequest();
    }

    @Test
    void an_unknown_organization_status_fails_closed_with_retry_after() throws InterruptedException {
        requestForOrganization("PAUSED").expectStatus().isEqualTo(503)
                .expectHeader().valueEquals("Retry-After", "5");

        assertNoDestinationRequest();
    }

    private WebTestClient.ResponseSpec requestForOrganization(String status) {
        UUID userId = UUID.randomUUID();
        String organizationId = UUID.randomUUID().toString();
        String sid = "sid-org-state";
        seedSession(redis, userId, sid);
        if (status != null) {
            seedOrganizationStatus(redis, organizationId, status);
        }
        String token = TokenFactory.person(userId, sid,
                builder -> builder.claim("org_id", organizationId));
        return client.get().uri("/api/users/me")
                .cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, token)
                .exchange();
    }

    private void assertNoDestinationRequest() throws InterruptedException {
        assertThat(DESTINATION.takeRequest(250, TimeUnit.MILLISECONDS)).isNull();
    }
}
