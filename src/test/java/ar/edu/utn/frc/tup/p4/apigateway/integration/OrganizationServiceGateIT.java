package ar.edu.utn.frc.tup.p4.apigateway.integration;

import ar.edu.utn.frc.tup.p4.apigateway.constants.ErrorTypes;
import ar.edu.utn.frc.tup.p4.apigateway.security.CookieOrHeaderBearerConverter;
import ar.edu.utn.frc.tup.p4.apigateway.support.AbstractGatewayTest;
import ar.edu.utn.frc.tup.p4.apigateway.support.TokenFactory;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.net.URI;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@org.springframework.test.context.TestPropertySource(properties = {
        "gateway.organizations.enabled-services.11111111-1111-1111-1111-111111111111[0]=*",
        "gateway.organizations.enabled-services.aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa[0]=users"
})
class OrganizationServiceGateIT extends AbstractGatewayTest {

    private static final String TEST_ORG_ID = "11111111-1111-1111-1111-111111111111";
    private static final String CONFIGURED_ORG_ID = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
    private static final String ASSESSMENT_PATH = "/api/practical-challenge/assessment/ingest";
    private static final String ASSESSMENT_SERVICE = "practical-challenge-service";

    @Autowired ReactiveStringRedisTemplate redis;

    @DynamicPropertySource
    public static void properties(DynamicPropertyRegistry registry) {
        AbstractGatewayTest.properties(registry);
        AbstractGatewayTest.practicalChallengeProperties(registry);
    }

    @ParameterizedTest(name = "TUP can use allowlisted segment {0}")
    @MethodSource("allowlistedSegments")
    void TUP_can_use_every_allowlisted_service_segment(String path) throws InterruptedException {
        requestAsPerson(path, TEST_ORG_ID, "STUDENT")
                .expectStatus().isOk();

        assertThat(lastRequestToDestination().getPath()).isEqualTo(path);
    }

    static Stream<String> allowlistedSegments() {
        return Stream.of(
                "/api/users/me",
                "/api/cursos/resource",
                "/api/practical-challenge/resource");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("configuredOrganizationPaths")
    void a_configured_organization_is_checked_against_the_exact_service_path(
            String description, String path, int status, String downstreamPath) throws InterruptedException {
        requestAsPerson(path, CONFIGURED_ORG_ID, "STUDENT")
                .expectStatus().isEqualTo(status);

        if (downstreamPath == null) {
            assertNoDestinationRequest();
        } else {
            assertThat(lastRequestToDestination().getPath()).isEqualTo(downstreamPath);
        }
    }

    static Stream<Arguments> configuredOrganizationPaths() {
        return Stream.of(
                arguments("users nested path", "/api/users/me", 200, "/api/users/me"),
                arguments("users root path", "/api/users", 200, "/api/users"),
                arguments("users trailing slash", "/api/users/", 200, "/api/users/"),
                arguments("cursos disabled", "/api/cursos/resource", 404, null),
                arguments("cursos trailing slash disabled", "/api/cursos/", 404, null),
                arguments("assessment service disabled", "/api/practical-challenge/resource", 404, null),
                arguments("similar users prefix", "/api/users-extra/resource", 404, null),
                arguments("encoded segment", "/api/%75sers/me", 404, null),
                arguments("encoded slash", "/api/cursos%2fresource", 400, null),
                arguments("encoded dot traversal from users", "/api/users/%2e%2e/cursos/resource", 400, null),
                arguments("dot traversal from users", "/api/users/../cursos/resource", 400, null),
                arguments("encoded dot traversal into users", "/api/cursos/%2e%2e/users/resource", 400, null));
    }

    @ParameterizedTest(name = "{0} principal reaches {1}")
    @MethodSource("allowedPrincipalTypes")
    void supported_principal_types_reach_their_allowlisted_service(
            String principalType, String path) throws InterruptedException {
        switch (principalType) {
            case "person" -> requestAsPerson(path, TEST_ORG_ID, "STUDENT").expectStatus().isOk();
            case "platform" -> requestAsPerson(path, null, "ADMIN").expectStatus().isOk();
            case "service" -> client.get().uri(gatewayUri(path))
                    .header("Authorization", "Bearer " + TokenFactory.service(
                            "cursos-service", "users-service", "users.profile.read"))
                    .exchange().expectStatus().isOk();
            case "assessment" -> requestAsAssessment(path).expectStatus().isOk();
            default -> throw new IllegalArgumentException("Unknown principal type: " + principalType);
        }

        assertThat(lastRequestToDestination().getPath()).isEqualTo(path);
    }

    static Stream<Arguments> allowedPrincipalTypes() {
        return Stream.of(
                arguments("person", "/api/users/me"),
                arguments("platform", "/api/users/me"),
                arguments("service", "/api/users/me"),
                arguments("assessment", ASSESSMENT_PATH));
    }

    @Test
    void a_public_route_is_available_without_identity() throws InterruptedException {
        client.post().uri(gatewayUri("/api/users/public/auth/login"))
                .exchange().expectStatus().isOk();

        assertThat(lastRequestToDestination().getPath()).isEqualTo("/api/users/public/auth/login");
    }

    @Test
    void a_public_looking_prefix_remains_private_and_does_not_reach_the_destination()
            throws InterruptedException {
        client.post().uri(gatewayUri("/api/users/publicity/auth/login"))
                .exchange().expectStatus().isUnauthorized();

        assertNoDestinationRequest();
    }

    @Test
    void a_service_without_org_id_is_rejected_on_a_tenant_route() throws InterruptedException {
        client.get().uri(gatewayUri("/api/users/profile/x"))
                .header("Authorization", "Bearer " + TokenFactory.service(
                        "cursos-service", "users-service", "users.profile.read"))
                .exchange().expectStatus().isForbidden()
                .expectHeader().contentType("application/problem+json")
                .expectBody().jsonPath("$.type").isEqualTo(ErrorTypes.ORGANIZATION_REQUIRED.toString());

        assertNoDestinationRequest();
    }

    @Test
    void a_service_without_org_id_reaches_the_legal_admin_platform_route() throws InterruptedException {
        String path = "/api/users/admin/legal/settings";
        client.get().uri(gatewayUri(path))
                .header("Authorization", "Bearer " + TokenFactory.service(
                        "cursos-service", "users-service", "users.legal-terms.read"))
                .exchange().expectStatus().isOk();

        RecordedRequest received = lastRequestToDestination();
        assertThat(received.getPath()).isEqualTo(path);
        assertThat(received.getHeader("X-Organization-Id")).isNull();
    }

    @Test
    void a_service_claim_derives_the_organization_header_and_accepts_an_equal_query()
            throws InterruptedException {
        seedOrganizationStatus(redis, TEST_ORG_ID, "ACTIVE");
        String token = TokenFactory.service("cursos-service", "users-service", "users.profile.read",
                builder -> builder.claim("org_id", TEST_ORG_ID));

        client.get().uri(gatewayUri("/api/users/profile/x?organization_id=" + TEST_ORG_ID))
                .header("Authorization", "Bearer " + token)
                .header("X-Organization-Id", "forged-organization")
                .exchange().expectStatus().isOk();

        RecordedRequest received = lastRequestToDestination();
        assertThat(received.getHeader("X-Organization-Id")).isEqualTo(TEST_ORG_ID);
        assertThat(received.getHeaders().values("X-Organization-Id")).containsExactly(TEST_ORG_ID);
    }

    @Test
    void a_query_for_another_organization_is_rejected_without_contacting_redis_or_the_micro()
            throws InterruptedException {
        seedOrganizationStatus(redis, TEST_ORG_ID, "ACTIVE");
        String token = TokenFactory.service("cursos-service", "users-service", "users.profile.read",
                builder -> builder.claim("org_id", TEST_ORG_ID));

        client.get().uri(gatewayUri("/api/users/profile/x?organization_id=" + CONFIGURED_ORG_ID))
                .header("Authorization", "Bearer " + token)
                .exchange().expectStatus().isForbidden()
                .expectHeader().contentType("application/problem+json")
                .expectBody().jsonPath("$.type").isEqualTo(ErrorTypes.ORGANIZATION_MISMATCH.toString());

        assertNoDestinationRequest();
    }

    @Test
    void a_malformed_organization_query_is_bad_request() throws InterruptedException {
        seedOrganizationStatus(redis, TEST_ORG_ID, "ACTIVE");
        String token = TokenFactory.service("cursos-service", "users-service", "users.profile.read",
                builder -> builder.claim("org_id", TEST_ORG_ID));

        client.get().uri(gatewayUri("/api/users/profile/x?organization_id=not-a-uuid"))
                .header("Authorization", "Bearer " + token)
                .exchange().expectStatus().isBadRequest()
                .expectHeader().contentType("application/problem+json");

        assertNoDestinationRequest();
    }

    @Test
    void a_person_query_cannot_change_the_organization_from_the_person_token() throws InterruptedException {
        requestAsPerson("/api/users/me?organization_id=" + CONFIGURED_ORG_ID, TEST_ORG_ID, "STUDENT")
                .expectStatus().isForbidden()
                .expectHeader().contentType("application/problem+json")
                .expectBody().jsonPath("$.type").isEqualTo(ErrorTypes.ORGANIZATION_MISMATCH.toString());

        assertNoDestinationRequest();
    }

    @Test
    void an_orgless_authz_service_call_does_not_need_or_accept_an_organization_header()
            throws InterruptedException {
        client.get().uri(gatewayUri("/api/users/internal/authz/users/123/permissions"))
                .header("Authorization", "Bearer " + TokenFactory.service(
                        "course-service", "users-service", "users.authz.read"))
                .header("X-Organization-Id", "forged-organization")
                .exchange().expectStatus().isOk();

        RecordedRequest received = lastRequestToDestination();
        assertThat(received.getPath()).isEqualTo("/api/users/internal/authz/users/123/permissions");
        assertThat(received.getHeader("X-Organization-Id")).isNull();
    }

    // An organization without a matrix entry uses default-enabled-services
    // (application.yml): an explicit list of registered segments, not "*".
    // That open default is a product decision made in e6d3bd5; these two
    // tests pin it, so tightening the default must update them on purpose.
    @ParameterizedTest(name = "an active unlisted organization reaches the default segment at {0}")
    @MethodSource("defaultEnabledServicePaths")
    void an_active_unlisted_organization_uses_the_default_service_list(String path)
            throws InterruptedException {
        requestAsPerson(path, UUID.randomUUID().toString(), "STUDENT")
                .expectStatus().isOk();

        assertThat(lastRequestToDestination().getPath()).isEqualTo(path);
    }

    static Stream<String> defaultEnabledServicePaths() {
        return Stream.of("/api/users/me", "/api/course/resource", "/api/practical-challenge/resource");
    }

    @Test
    void an_active_unlisted_organization_is_denied_a_segment_outside_the_default_list()
            throws InterruptedException {
        // cursos is allowlisted for routing but is not in default-enabled-services.
        requestAsPerson("/api/cursos/resource", UUID.randomUUID().toString(), "STUDENT")
                .expectStatus().isNotFound();

        assertNoDestinationRequest();
    }

    @Test
    void a_person_token_without_organization_is_rejected_on_an_organization_route()
            throws InterruptedException {
        requestAsPerson("/api/users/profile/x", null, "STUDENT")
                .expectStatus().isNotFound()
                .expectBody().jsonPath("$.type").value(value ->
                        assertThat((String) value).endsWith("/route-not-found"));

        assertNoDestinationRequest();
    }

    @Test
    void a_platform_account_without_org_id_is_rejected_on_an_organization_route()
            throws InterruptedException {
        requestAsPerson("/api/users/organizations/santoro", null, "ADMIN")
                .expectStatus().isNotFound()
                .expectHeader().contentType("application/problem+json")
                .expectBody()
                .jsonPath("$.type").isEqualTo(ErrorTypes.ROUTE_NOT_FOUND.toString());

        assertNoDestinationRequest();
    }

    @Test
    void a_platform_account_without_org_id_uses_the_new_session_key_and_remains_valid()
            throws InterruptedException {
        requestAsPerson("/api/users/me", null, "ADMIN").expectStatus().isOk();

        RecordedRequest received = lastRequestToDestination();
        assertThat(received.getPath()).isEqualTo("/api/users/me");
        assertThat(received.getHeader("X-Organization-Id")).isNull();
    }

    @Test
    void a_platform_account_without_org_id_can_use_the_platform_namespace()
            throws InterruptedException {
        requestAsPerson("/api/users/platform/organizations", null, "ADMIN")
                .expectStatus().isOk();

        RecordedRequest received = lastRequestToDestination();
        assertThat(received.getPath()).isEqualTo("/api/users/platform/organizations");
        assertThat(received.getHeader("X-Organization-Id")).isNull();
    }

    @ParameterizedTest
    @MethodSource("platformAccountPaths")
    void platform_accounts_reach_self_service_without_an_invented_organization(String path)
            throws InterruptedException {
        requestAsPerson(path, null, "ADMIN").expectStatus().isOk();

        RecordedRequest received = lastRequestToDestination();
        assertThat(received.getPath()).isEqualTo(path);
        assertThat(received.getHeader("X-Organization-Id")).isNull();
    }

    static Stream<String> platformAccountPaths() {
        return Stream.of("/api/users/me/capabilities", "/api/users/me/onboarding",
                "/api/users/auth/password/change", "/api/users/auth/logout", "/api/users/auth/sessions",
                "/api/users/permissions/catalogue", "/api/users/packs", "/api/users/packs/example",
                "/api/users/access/example", "/api/users/admin/legal/terms-versions",
                "/api/users/admin/legal/settings");
    }

    @Test
    void a_legacy_person_token_without_org_id_is_rejected_even_if_its_old_key_exists()
            throws InterruptedException {
        UUID userId = UUID.randomUUID();
        redis.opsForValue().set("session:" + userId, "sid-1").block();

        client.get().uri(gatewayUri("/api/users/me"))
                .cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, TokenFactory.person(userId, "sid-1"))
                .exchange().expectStatus().isUnauthorized();

        assertNoDestinationRequest();
    }

    private WebTestClient.ResponseSpec requestAsPerson(String path, String organizationId, String role) {
        UUID userId = UUID.randomUUID();
        String sid = "sid-1";
        seedSession(redis, userId, sid);
        if (organizationId != null) {
            seedOrganizationStatus(redis, organizationId, "ACTIVE");
        }
        String token = TokenFactory.person(userId, sid, builder -> {
            builder.claim("roles", List.of(role));
            if (organizationId != null) {
                builder.claim("org_id", organizationId);
            }
        });
        return client.get().uri(gatewayUri(path))
                .cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, token)
                .exchange();
    }

    private WebTestClient.ResponseSpec requestAsAssessment(String path) {
        UUID attemptId = UUID.randomUUID();
        redis.opsForValue().set("assessment:" + attemptId, "active").block();
        String token = TokenFactory.assessment(UUID.randomUUID(), attemptId,
                ASSESSMENT_SERVICE, "assessment.ingest");
        return client.get().uri(gatewayUri(path))
                .header("Authorization", "Bearer " + token)
                .exchange();
    }

    private URI gatewayUri(String path) {
        return URI.create("http://localhost:" + port + path);
    }

    private void assertNoDestinationRequest() throws InterruptedException {
        assertThat(DESTINATION.takeRequest(250, TimeUnit.MILLISECONDS)).isNull();
    }
}
