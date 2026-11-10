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

/**
 * Pins the platform-account access to the LLM admin prefix and the service-only
 * contract of the LLM internal prefix.
 */
class LlmGatewayAccessIT extends AbstractGatewayTest {

    private static final String ADMIN_CONSUMPTION = "/api/llm/admin/consumption";
    private static final String HELP_MANUALS = "/api/llm/v1/help/manuals";
    private static final String INTERNAL_PURCHASE = "/api/llm/internal/credit-purchases";
    private static final String PURCHASE_SCOPE = "llm.credit-purchase.manage";

    @Autowired
    private ReactiveStringRedisTemplate redis;

    @Test
    void a_platform_account_reaches_the_llm_admin_prefix_without_an_organization() throws InterruptedException {
        UUID userId = UUID.randomUUID();
        String sid = "sid-llm-platform";
        seedSession(redis, userId, sid);

        client.get().uri(ADMIN_CONSUMPTION)
                .cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE,
                        TokenFactory.person(userId, sid, builder -> builder.claim("roles", List.of("ADMIN"))))
                .exchange().expectStatus().isOk();

        RecordedRequest received = lastRequestToDestination();
        assertThat(received.getPath()).isEqualTo(ADMIN_CONSUMPTION);
        assertThat(received.getHeader(IdentityHeaders.USER_ID)).isEqualTo(userId.toString());
        assertThat(received.getHeader(IdentityHeaders.ORGANIZATION_ID)).isNull();
    }

    @Test
    void a_platform_account_cannot_use_an_organization_llm_route() throws InterruptedException {
        UUID userId = UUID.randomUUID();
        String sid = "sid-llm-platform-scope";
        seedSession(redis, userId, sid);

        client.get().uri("/api/llm/courses/" + UUID.randomUUID() + "/rubrics")
                .cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE,
                        TokenFactory.person(userId, sid, builder -> builder.claim("roles", List.of("ADMIN"))))
                .exchange().expectStatus().isNotFound()
                .expectBody().jsonPath("$.code").isEqualTo("ROUTE_NOT_FOUND");

        assertThat(DESTINATION.takeRequest(250, TimeUnit.MILLISECONDS)).isNull();
    }

    @Test
    void a_platform_account_uploads_a_help_manual_without_an_organization() throws InterruptedException {
        UUID userId = UUID.randomUUID();
        String sid = "sid-llm-help-upload";
        seedSession(redis, userId, sid);

        client.post().uri(HELP_MANUALS)
                .cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, platformAdmin(userId, sid))
                .header(IdentityHeaders.ORGANIZATION_ID, "forged-organization")
                .exchange().expectStatus().isOk();

        RecordedRequest received = lastRequestToDestination();
        assertThat(received.getPath()).isEqualTo(HELP_MANUALS);
        assertThat(received.getMethod()).isEqualTo("POST");
        assertThat(received.getHeader(IdentityHeaders.USER_ID)).isEqualTo(userId.toString());
        assertThat(received.getHeader(IdentityHeaders.ORGANIZATION_ID)).isNull();
    }

    @Test
    void a_platform_account_reads_and_deletes_a_help_manual_without_an_organization()
            throws InterruptedException {
        UUID userId = UUID.randomUUID();
        String sid = "sid-llm-help-manage";
        seedSession(redis, userId, sid);
        String manual = HELP_MANUALS + "/" + UUID.randomUUID();

        client.get().uri(manual + "/file")
                .cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, platformAdmin(userId, sid))
                .exchange().expectStatus().isOk();
        assertThat(lastRequestToDestination().getPath()).isEqualTo(manual + "/file");

        client.delete().uri(manual)
                .cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, platformAdmin(userId, sid))
                .exchange().expectStatus().isOk();
        RecordedRequest deleted = lastRequestToDestination();
        assertThat(deleted.getPath()).isEqualTo(manual);
        assertThat(deleted.getMethod()).isEqualTo("DELETE");
    }

    @Test
    void a_platform_account_cannot_use_the_help_chat_without_an_organization() throws InterruptedException {
        UUID userId = UUID.randomUUID();
        String sid = "sid-llm-help-chat";
        seedSession(redis, userId, sid);

        client.post().uri("/api/llm/v1/help/chat")
                .cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, platformAdmin(userId, sid))
                .exchange().expectStatus().isNotFound()
                .expectBody().jsonPath("$.code").isEqualTo("ROUTE_NOT_FOUND");

        assertNoDestinationRequest();
    }

    @Test
    void a_market_service_token_reaches_the_llm_internal_prefix_with_its_validated_identity()
            throws InterruptedException {
        seedOrganizationStatus(redis, TEST_ORGANIZATION_ID, "ACTIVE");
        String token = TokenFactory.service("market-service", "llm-service", PURCHASE_SCOPE,
                builder -> builder.claim("org_id", TEST_ORGANIZATION_ID));

        client.post().uri(INTERNAL_PURCHASE)
                .header("Authorization", "Bearer " + token)
                .header(IdentityHeaders.PRINCIPAL_TYPE, "user")
                .header(IdentityHeaders.SERVICE_ID, "forged-service")
                .header(IdentityHeaders.SERVICE_SCOPES, "llm.credit-pool.manage")
                .header(IdentityHeaders.ORGANIZATION_ID, "forged-organization")
                .exchange().expectStatus().isOk();

        RecordedRequest received = lastRequestToDestination();
        assertThat(received.getPath()).isEqualTo(INTERNAL_PURCHASE);
        assertThat(received.getMethod()).isEqualTo("POST");
        assertThat(received.getHeader(IdentityHeaders.PRINCIPAL_TYPE)).isEqualTo("service");
        assertThat(received.getHeader(IdentityHeaders.SERVICE_ID)).isEqualTo("market-service");
        assertThat(received.getHeader(IdentityHeaders.SERVICE_SCOPES))
                .isEqualTo("MS," + PURCHASE_SCOPE);
        assertThat(received.getHeader(IdentityHeaders.ORGANIZATION_ID)).isEqualTo(TEST_ORGANIZATION_ID);
    }

    @Test
    void a_person_session_is_rejected_on_the_llm_internal_prefix() throws InterruptedException {
        UUID userId = UUID.randomUUID();
        String sid = "sid-llm-internal-person";
        seedSession(redis, userId, sid);

        client.post().uri(INTERNAL_PURCHASE)
                .cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE,
                        TokenFactory.person(userId, sid, builder -> builder
                                .claim("roles", List.of("ADMIN"))
                                .claim("org_id", TEST_ORGANIZATION_ID)))
                .exchange().expectStatus().isForbidden()
                .expectHeader().contentType("application/problem+json")
                .expectBody().jsonPath("$.type").value(value ->
                        assertThat((String) value).endsWith("/access-denied"));

        assertNoDestinationRequest();
    }

    @Test
    void the_llm_internal_prefix_requires_a_token() throws InterruptedException {
        client.post().uri(INTERNAL_PURCHASE)
                .exchange().expectStatus().isUnauthorized()
                .expectHeader().contentType("application/problem+json");

        assertNoDestinationRequest();
    }

    @Test
    void a_service_token_for_another_destination_is_rejected_on_the_llm_internal_prefix()
            throws InterruptedException {
        String token = TokenFactory.service("market-service", "users-service", PURCHASE_SCOPE,
                builder -> builder.claim("org_id", TEST_ORGANIZATION_ID));

        client.post().uri(INTERNAL_PURCHASE)
                .header("Authorization", "Bearer " + token)
                .exchange().expectStatus().isForbidden()
                .expectBody().jsonPath("$.type").value(value ->
                        assertThat((String) value).endsWith("/invalid-audience"));

        assertNoDestinationRequest();
    }

    @Test
    void a_service_token_without_an_organization_is_rejected_on_the_llm_internal_prefix()
            throws InterruptedException {
        String token = TokenFactory.service("market-service", "llm-service", PURCHASE_SCOPE);

        client.post().uri(INTERNAL_PURCHASE)
                .header("Authorization", "Bearer " + token)
                .exchange().expectStatus().isForbidden()
                .expectBody().jsonPath("$.type").value(value ->
                        assertThat((String) value).endsWith("/organization-required"));

        assertNoDestinationRequest();
    }

    private static String platformAdmin(UUID userId, String sid) {
        return TokenFactory.person(userId, sid, builder -> builder.claim("roles", List.of("ADMIN")));
    }

    private void assertNoDestinationRequest() throws InterruptedException {
        assertThat(DESTINATION.takeRequest(250, TimeUnit.MILLISECONDS)).isNull();
    }
}
