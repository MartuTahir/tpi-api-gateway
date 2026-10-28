package ar.edu.utn.frc.tup.p4.apigateway.integration;

import ar.edu.utn.frc.tup.p4.apigateway.constants.IdentityHeaders;
import ar.edu.utn.frc.tup.p4.apigateway.security.CookieOrHeaderBearerConverter;
import ar.edu.utn.frc.tup.p4.apigateway.support.AbstractGatewayTest;
import ar.edu.utn.frc.tup.p4.apigateway.support.TokenFactory;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/** Pins the platform-only Notifications routes and its token-authenticated webhook. */
class NotificationsGatewayAccessIT extends AbstractGatewayTest {

    private static final String ADMIN_CATEGORIES = "/api/notifications/admin/notification-categories";
    private static final String BOUNCE_WEBHOOK = "/api/notifications/mailing/bounces";
    private static final String TEST_ORG_ID = "11111111-1111-1111-1111-111111111111";

    @Autowired
    private ReactiveStringRedisTemplate redis;

    @Test
    void a_platform_account_reaches_the_notifications_admin_prefix_without_an_organization()
            throws InterruptedException {
        UUID userId = UUID.randomUUID();
        String sid = "sid-notifications-platform";
        seedSession(redis, userId, sid);

        client.get().uri(ADMIN_CATEGORIES)
                .cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE,
                        TokenFactory.person(userId, sid, builder -> builder.claim("roles", List.of("ADMIN"))))
                .exchange().expectStatus().isOk();

        RecordedRequest received = lastRequestToDestination();
        assertThat(received.getPath()).isEqualTo(ADMIN_CATEGORIES);
        assertThat(received.getHeader(IdentityHeaders.USER_ID)).isEqualTo(userId.toString());
        assertThat(received.getHeader(IdentityHeaders.ORGANIZATION_ID)).isNull();
    }

    @Test
    void an_organization_admin_reaches_notifications_for_the_service_scope_check()
            throws InterruptedException {
        UUID userId = UUID.randomUUID();
        String sid = "sid-notifications-organization";
        seedSession(redis, userId, sid);
        seedOrganizationStatus(redis, TEST_ORG_ID, "ACTIVE");

        client.get().uri(ADMIN_CATEGORIES)
                .cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE,
                        TokenFactory.person(userId, sid, builder -> {
                            builder.claim("roles", List.of("ADMIN"));
                            builder.claim("org_id", TEST_ORG_ID);
                        }))
                .exchange().expectStatus().isOk();

        RecordedRequest received = lastRequestToDestination();
        assertThat(received.getPath()).isEqualTo(ADMIN_CATEGORIES);
        assertThat(received.getHeader(IdentityHeaders.ORGANIZATION_ID)).isEqualTo(TEST_ORG_ID);
    }

    @Test
    void a_platform_account_cannot_use_an_organization_notifications_route() throws InterruptedException {
        UUID userId = UUID.randomUUID();
        String sid = "sid-notifications-platform-scope";
        seedSession(redis, userId, sid);

        client.get().uri("/api/notifications/chat/conversations")
                .cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE,
                        TokenFactory.person(userId, sid, builder -> builder.claim("roles", List.of("ADMIN"))))
                .exchange().expectStatus().isNotFound()
                .expectBody().jsonPath("$.code").isEqualTo("ROUTE_NOT_FOUND");

        assertNoDestinationRequest();
    }

    @Test
    void the_bounce_webhook_is_public_only_at_its_exact_path_and_strips_spoofed_identity()
            throws InterruptedException {
        client.post().uri(BOUNCE_WEBHOOK)
                .cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, "not-a-jwt")
                .header("X-Mail-Bounce-Token", "test-webhook-token")
                .header(IdentityHeaders.PRINCIPAL_TYPE, "user")
                .header(IdentityHeaders.USER_ID, "spoofed-user")
                .header(IdentityHeaders.ORGANIZATION_ID, "spoofed-organization")
                .header(IdentityHeaders.USER_ROLES, "ADMIN")
                .bodyValue("{\"eventId\":\"unmatched-event\",\"kind\":\"HARD\"}")
                .exchange().expectStatus().isOk();

        RecordedRequest received = lastRequestToDestination();
        assertThat(received.getPath()).isEqualTo(BOUNCE_WEBHOOK);
        assertThat(received.getHeader("X-Mail-Bounce-Token")).isEqualTo("test-webhook-token");
        assertThat(IdentityHeaders.RESERVED).allSatisfy(header ->
                assertThat(received.getHeader(header)).as(header).isNull());
    }

    @Test
    void a_lookalike_bounce_path_stays_private() throws InterruptedException {
        client.post().uri(BOUNCE_WEBHOOK + "/other")
                .header("X-Mail-Bounce-Token", "test-webhook-token")
                .exchange().expectStatus().isUnauthorized();

        assertNoDestinationRequest();
    }

    @Test
    void spoofed_identity_headers_do_not_open_notifications_admin_routes() throws InterruptedException {
        client.get().uri(ADMIN_CATEGORIES)
                .header(IdentityHeaders.PRINCIPAL_TYPE, "user")
                .header(IdentityHeaders.USER_ID, UUID.randomUUID().toString())
                .header(IdentityHeaders.USER_ROLES, "ADMIN")
                .exchange().expectStatus().isUnauthorized();

        assertNoDestinationRequest();
    }

    private void assertNoDestinationRequest() throws InterruptedException {
        assertThat(DESTINATION.takeRequest(250, TimeUnit.MILLISECONDS)).isNull();
    }
}
