package ar.edu.utn.frc.tup.p4.apigateway.integration;

import ar.edu.utn.frc.tup.p4.apigateway.constants.IdentityHeaders;
import ar.edu.utn.frc.tup.p4.apigateway.security.CookieOrHeaderBearerConverter;
import ar.edu.utn.frc.tup.p4.apigateway.support.AbstractGatewayTest;
import ar.edu.utn.frc.tup.p4.apigateway.support.TokenFactory;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;

import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/** The agent principal through the whole pipeline, with real Redis and a recording destination. */
class AgentPrincipalIT extends AbstractGatewayTest {

    private static final String PATH = "/api/course/course-cohorts/me";

    @Autowired ReactiveStringRedisTemplate redis;

    private final UUID professor = UUID.randomUUID();
    private final UUID organization = UUID.fromString(TEST_ORGANIZATION_ID);
    private final UUID patId = UUID.randomUUID();

    @BeforeEach
    void seedOrganization() {
        seedOrganizationStatus(redis, TEST_ORGANIZATION_ID, "ACTIVE");
    }

    private String token(String scope) {
        return TokenFactory.agent(professor, organization, patId, scope, b -> { });
    }

    private void seedPat() {
        redis.opsForValue().set("agent:" + patId, "1791547200").block();
    }

    private void assertNoDestinationRequest() throws InterruptedException {
        assertThat(DESTINATION.takeRequest(150, TimeUnit.MILLISECONDS)).isNull();
    }

    @Test
    void an_active_agent_on_an_allowed_route_reaches_the_service_presented_as_a_professor()
            throws InterruptedException {
        seedPat();

        client.get().uri(PATH).header("Authorization", "Bearer " + token("agent.read"))
                .header(IdentityHeaders.AGENT_SCOPES, "agent.rubric.write")
                .header(IdentityHeaders.USER_ROLES, "ADMIN")
                .exchange().expectStatus().isOk();

        RecordedRequest received = lastRequestToDestination();
        assertThat(received.getHeader(IdentityHeaders.PRINCIPAL_TYPE)).isEqualTo("user");
        assertThat(received.getHeader(IdentityHeaders.USER_ID)).isEqualTo(professor.toString());
        assertThat(received.getHeader(IdentityHeaders.USER_ROLES)).isEqualTo("PROFESSOR");
        assertThat(received.getHeader(IdentityHeaders.ORGANIZATION_ID)).isEqualTo(TEST_ORGANIZATION_ID);
        assertThat(received.getHeader(IdentityHeaders.AGENT_CLIENT_ID)).isEqualTo("claude-code");
        assertThat(received.getHeader(IdentityHeaders.AGENT_SCOPES)).isEqualTo("agent.read");
        assertThat(received.getHeader(IdentityHeaders.SESSION_ID)).isNull();
    }

    @Test
    void a_revoked_token_with_a_live_jwt_is_401_agent_revoked() throws InterruptedException {
        client.get().uri(PATH).header("Authorization", "Bearer " + token("agent.read"))
                .exchange().expectStatus().isUnauthorized()
                .expectBody().jsonPath("$.code").isEqualTo("GATEWAY_AGENT_REVOKED");

        assertNoDestinationRequest();
    }

    @Test
    void an_agent_jwt_past_its_exp_is_401_agent_token_expired_even_beyond_the_clock_skew()
            throws InterruptedException {
        seedPat();
        String longGone = TokenFactory.agent(professor, organization, patId, "agent.read",
                b -> b.issueTime(java.util.Date.from(java.time.Instant.now().minusSeconds(900)))
                        .expirationTime(java.util.Date.from(java.time.Instant.now().minusSeconds(300))));

        client.get().uri(PATH).header("Authorization", "Bearer " + longGone)
                .exchange().expectStatus().isUnauthorized()
                .expectBody().jsonPath("$.code").isEqualTo("GATEWAY_AGENT_TOKEN_EXPIRED");

        assertNoDestinationRequest();
    }

    @Test
    void revoking_takes_effect_on_the_very_next_request() throws InterruptedException {
        seedPat();
        String bearer = "Bearer " + token("agent.read");
        client.get().uri(PATH).header("Authorization", bearer).exchange().expectStatus().isOk();
        lastRequestToDestination();

        redis.delete("agent:" + patId).block();

        client.get().uri(PATH).header("Authorization", bearer).exchange().expectStatus().isUnauthorized();
        assertNoDestinationRequest();
    }

    @Test
    void the_cookie_channel_is_rejected() throws InterruptedException {
        seedPat();

        client.get().uri(PATH)
                .cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, token("agent.read"))
                .exchange().expectStatus().isUnauthorized();

        assertNoDestinationRequest();
    }

    @Test
    void a_foreign_audience_or_a_missing_organization_never_reaches_the_service() throws InterruptedException {
        seedPat();
        String foreignAudience = TokenFactory.agent(professor, organization, patId, "agent.read",
                b -> b.audience("course-service"));
        String noOrganization = TokenFactory.agent(professor, organization, patId, "agent.read",
                b -> b.claim("org_id", null));

        client.get().uri(PATH).header("Authorization", "Bearer " + foreignAudience)
                .exchange().expectStatus().isUnauthorized();
        client.get().uri(PATH).header("Authorization", "Bearer " + noOrganization)
                .exchange().expectStatus().isUnauthorized();

        assertNoDestinationRequest();
    }

    @Test
    void a_suspended_account_is_refused() throws InterruptedException {
        seedPat();
        String suspended = TokenFactory.agent(professor, organization, patId, "agent.read",
                b -> b.claim("est", "SUSPENDED"));

        client.get().uri(PATH).header("Authorization", "Bearer " + suspended)
                .exchange().expectStatus().isForbidden();

        assertNoDestinationRequest();
    }

    @Test
    void routes_outside_the_allowlist_and_everything_under_users_are_403_without_reaching_the_service()
            throws InterruptedException {
        seedPat();
        String bearer = "Bearer " + token("agent.read agent.draft agent.rubric.write");

        client.get().uri("/api/users/me").header("Authorization", bearer)
                .exchange().expectStatus().isForbidden()
                .expectBody().jsonPath("$.reason").isEqualTo("agent-route-not-allowed");
        client.post().uri("/api/users/auth/agent-tokens").header("Authorization", bearer)
                .exchange().expectStatus().isForbidden();
        client.patch().uri("/api/course/course-cohorts/9/activate").header("Authorization", bearer)
                .exchange().expectStatus().isForbidden();
        client.get().uri("/api/course/course-cohorts/9/students").header("Authorization", bearer)
                .exchange().expectStatus().isForbidden();

        assertNoDestinationRequest();
    }

    @Test
    void a_missing_scope_is_403_with_the_required_scope() throws InterruptedException {
        seedPat();

        client.post().uri("/api/course/course-cohorts")
                .header("Authorization", "Bearer " + token("agent.read"))
                .exchange().expectStatus().isForbidden()
                .expectBody().jsonPath("$.reason").isEqualTo("agent-scope-missing")
                .jsonPath("$.required_scope").isEqualTo("agent.draft");

        assertNoDestinationRequest();
    }

    @Test
    void forged_agent_headers_are_stripped_on_a_public_route() throws InterruptedException {
        client.get().uri("/api/users/public/ping")
                .header(IdentityHeaders.AGENT_CLIENT_ID, "forged")
                .header(IdentityHeaders.AGENT_SCOPES, "agent.draft")
                .exchange();

        RecordedRequest received = lastRequestToDestination();
        assertThat(received.getHeader(IdentityHeaders.AGENT_CLIENT_ID)).isNull();
        assertThat(received.getHeader(IdentityHeaders.AGENT_SCOPES)).isNull();
    }
}
