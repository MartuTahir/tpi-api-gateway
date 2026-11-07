package ar.edu.utn.frc.tup.p4.apigateway.integration;

import ar.edu.utn.frc.tup.p4.apigateway.constants.IdentityHeaders;
import ar.edu.utn.frc.tup.p4.apigateway.security.CookieOrHeaderBearerConverter;
import ar.edu.utn.frc.tup.p4.apigateway.support.AbstractGatewayTest;
import ar.edu.utn.frc.tup.p4.apigateway.support.TokenFactory;
import com.nimbusds.jwt.JWTClaimsSet;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;

import java.util.UUID;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;

class IdentityPropagationIT extends AbstractGatewayTest {

    private static final UUID TEST_ORG_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");

    @Autowired ReactiveStringRedisTemplate redis;

    private String tokenFor(UUID u) {
        seedSession(redis, u, "sid-1");
        return TokenFactory.person(u, "sid-1");
    }

    private String serviceToken() {
        return serviceToken(builder -> { });
    }

    private String serviceToken(Consumer<JWTClaimsSet.Builder> customizer) {
        seedOrganizationStatus(redis, TEST_ORG_ID.toString(), "ACTIVE");
        return TokenFactory.service("cursos-service", "users-service", "users.profile.read", builder -> {
            builder.claim("org_id", TEST_ORG_ID.toString());
            customizer.accept(builder);
        });
    }

    @Test
    void a_FORGED_identity_header_is_replaced_by_the_token_one()
            throws InterruptedException {
        // DoD criterion #10. THE gateway security test: if this one fails,
        // anyone is ADMIN by sending a header.
        UUID real = UUID.randomUUID();
        UUID attacker = UUID.randomUUID();
        seedSession(redis, real, "sid-1");
        seedOrganizationStatus(redis, TEST_ORG_ID.toString(), "ACTIVE");

        client.get().uri("/api/users/me")
                .cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE,
                        TokenFactory.person(real, "sid-1", builder -> builder.claim(
                                "org_id", TEST_ORG_ID.toString())))
                .headers(headers -> {
                    headers.add(IdentityHeaders.USER_ID, attacker.toString());
                    headers.add("x-uSeR-iD", "duplicate-user-id");
                    headers.add(IdentityHeaders.ORGANIZATION_ID, attacker.toString());
                    headers.add("x-organization-id", "duplicate-organization-id");
                    headers.add(IdentityHeaders.DELEGATED_USER, attacker.toString());
                    headers.add("x-delegated-user", "duplicate-delegated-user");
                    headers.add("on_behalf_of", attacker.toString());
                    headers.add("ON_BEHALF_OF", "duplicate-on-behalf-of");
                })
                .header(IdentityHeaders.USER_ROLES, "ADMIN")
                .header(IdentityHeaders.SESSION_ID, "forged-session")
                .header(IdentityHeaders.PRINCIPAL_TYPE, "service")
                .header(IdentityHeaders.ATTEMPT_ID, "forged-attempt")
                .header(IdentityHeaders.ASSESSMENT_SCOPES, "assessment.submit")
                .exchange().expectStatus().isOk();

        RecordedRequest received = lastRequestToDestination();
        assertThat(received.getHeader(IdentityHeaders.USER_ID)).isEqualTo(real.toString());
        assertThat(received.getHeaders().values(IdentityHeaders.USER_ID)).containsExactly(real.toString());
        assertThat(received.getHeader(IdentityHeaders.ORGANIZATION_ID)).isEqualTo(TEST_ORG_ID.toString());
        assertThat(received.getHeaders().values(IdentityHeaders.ORGANIZATION_ID))
                .containsExactly(TEST_ORG_ID.toString());
        assertThat(received.getHeader(IdentityHeaders.DELEGATED_USER)).isNull();
        assertThat(received.getHeaders().values(IdentityHeaders.DELEGATED_USER)).isEmpty();
        assertThat(received.getHeader("on_behalf_of")).isNull();
        assertThat(received.getHeaders().values("on_behalf_of")).isEmpty();
        assertThat(received.getHeader(IdentityHeaders.USER_ROLES)).isEqualTo("STUDENT");
        assertThat(received.getHeader(IdentityHeaders.PRINCIPAL_TYPE)).isEqualTo("user");
        assertThat(received.getHeader(IdentityHeaders.SESSION_ID)).isEqualTo("sid-1");
        assertThat(received.getHeader(IdentityHeaders.ATTEMPT_ID)).isNull();
        assertThat(received.getHeader(IdentityHeaders.ASSESSMENT_SCOPES)).isNull();
    }

    @Test
    void on_a_PUBLIC_route_the_incoming_headers_are_STRIPPED_and_none_is_injected()
            throws InterruptedException {
        // Seeing no X-Principal-Type, the destination knows it is public traffic.
        // If the stripping did not apply on public routes it would be the
        // biggest hole of all: a tokenless route where you declare yourself ADMIN.
        client.post().uri("/api/users/public/auth/login")
                .header(IdentityHeaders.USER_ID, UUID.randomUUID().toString())
                .header(IdentityHeaders.ORGANIZATION_ID, UUID.randomUUID().toString())
                .header(IdentityHeaders.DELEGATED_USER, UUID.randomUUID().toString())
                .header("On_BeHaLf_Of", "forged-actor", "duplicate-actor")
                .header(IdentityHeaders.USER_ROLES, "ADMIN")
                .header(IdentityHeaders.SESSION_ID, "forged-session")
                .header(IdentityHeaders.ATTEMPT_ID, "forged-attempt")
                .header(IdentityHeaders.ASSESSMENT_SCOPES, "assessment.submit")
                .exchange().expectStatus().isOk();

        RecordedRequest received = lastRequestToDestination();
        assertThat(received.getHeader(IdentityHeaders.USER_ID)).isNull();
        assertThat(received.getHeaders().values(IdentityHeaders.USER_ID)).isEmpty();
        assertThat(received.getHeader(IdentityHeaders.ORGANIZATION_ID)).isNull();
        assertThat(received.getHeaders().values(IdentityHeaders.ORGANIZATION_ID)).isEmpty();
        assertThat(received.getHeader(IdentityHeaders.DELEGATED_USER)).isNull();
        assertThat(received.getHeaders().values(IdentityHeaders.DELEGATED_USER)).isEmpty();
        assertThat(received.getHeader("on_behalf_of")).isNull();
        assertThat(received.getHeaders().values("on_behalf_of")).isEmpty();
        assertThat(received.getHeader(IdentityHeaders.USER_ROLES)).isNull();
        assertThat(received.getHeader(IdentityHeaders.PRINCIPAL_TYPE)).isNull();
        assertThat(received.getHeader(IdentityHeaders.SESSION_ID)).isNull();
        assertThat(received.getHeader(IdentityHeaders.ATTEMPT_ID)).isNull();
        assertThat(received.getHeader(IdentityHeaders.ASSESSMENT_SCOPES)).isNull();
    }

    @Test
    void a_service_token_injects_X_Service_Id_and_X_Service_Scopes()
            throws InterruptedException {
        client.get().uri("/api/users/profile/x")
                .header("Authorization", "Bearer " + serviceToken())
                .header(IdentityHeaders.ORGANIZATION_ID, "forged-service-organization")
                .header(IdentityHeaders.ATTEMPT_ID, "forged-attempt")
                .header(IdentityHeaders.ASSESSMENT_SCOPES, "assessment.submit")
                .exchange().expectStatus().isOk();

        RecordedRequest received = lastRequestToDestination();
        assertThat(received.getHeader(IdentityHeaders.PRINCIPAL_TYPE)).isEqualTo("service");
        assertThat(received.getHeader(IdentityHeaders.SERVICE_ID)).isEqualTo("cursos-service");
        // DEC-05: MS first, comma with no space.
        assertThat(received.getHeader(IdentityHeaders.SERVICE_SCOPES))
                .isEqualTo("MS,users.profile.read");
        assertThat(received.getHeader(IdentityHeaders.ORGANIZATION_ID)).isEqualTo(TEST_ORG_ID.toString());
        assertThat(received.getHeaders().values(IdentityHeaders.ORGANIZATION_ID))
                .containsExactly(TEST_ORG_ID.toString());
        // A service token carries no person headers.
        assertThat(received.getHeader(IdentityHeaders.USER_ID)).isNull();
        assertThat(received.getHeader(IdentityHeaders.SESSION_ID)).isNull();
        assertThat(received.getHeader(IdentityHeaders.ATTEMPT_ID)).isNull();
        assertThat(received.getHeader(IdentityHeaders.ASSESSMENT_SCOPES)).isNull();
    }

    @Test
    void a_service_without_org_id_on_an_orgless_route_cannot_forward_a_forged_organization()
            throws InterruptedException {
        client.get().uri("/api/users/internal/authz/users/123/permissions")
                .header("Authorization", "Bearer " + TokenFactory.service(
                        "course-service", "users-service", "users.authz.read"))
                .header(IdentityHeaders.ORGANIZATION_ID, "forged-organization")
                .exchange().expectStatus().isOk();

        RecordedRequest received = lastRequestToDestination();
        assertThat(received.getHeader(IdentityHeaders.ORGANIZATION_ID)).isNull();
        assertThat(received.getHeaders().values(IdentityHeaders.ORGANIZATION_ID)).isEmpty();
    }

    @Test
    void a_signed_delegated_actor_is_forwarded_only_from_a_service_token()
            throws InterruptedException {
        String actor = UUID.randomUUID().toString();
        String token = serviceToken(builder -> builder.claim("on_behalf_of", actor));

        client.get().uri("/api/users/profile/x")
                .header("Authorization", "Bearer " + token)
                .header(IdentityHeaders.DELEGATED_USER, "forged-client-actor", "duplicate-client-actor")
                .header("on_behalf_of", "forged-raw-actor", "duplicate-raw-actor")
                .exchange().expectStatus().isOk();

        RecordedRequest received = lastRequestToDestination();
        assertThat(received.getHeader(IdentityHeaders.DELEGATED_USER)).isEqualTo(actor);
        assertThat(received.getHeader("on_behalf_of")).isNull();
        assertThat(received.getHeader(IdentityHeaders.USER_ID)).isNull();
    }

    @Test
    void a_service_token_does_not_make_a_client_delegated_user_header_trusted()
            throws InterruptedException {
        client.get().uri("/api/users/profile/x")
                .header("Authorization", "Bearer " + serviceToken())
                .header(IdentityHeaders.DELEGATED_USER, "forged-client-actor")
                .exchange().expectStatus().isOk();

        assertThat(lastRequestToDestination().getHeader(IdentityHeaders.DELEGATED_USER)).isNull();
    }

    @Test
    void a_public_route_does_not_accept_delegation_even_with_a_service_token()
            throws InterruptedException {
        String actor = UUID.randomUUID().toString();
        String token = serviceToken(builder -> builder.claim("on_behalf_of", actor));

        client.post().uri("/api/users/public/auth/login")
                .header("Authorization", "Bearer " + token)
                .header(IdentityHeaders.DELEGATED_USER, "forged-client-actor")
                .exchange().expectStatus().isOk();

        RecordedRequest received = lastRequestToDestination();
        assertThat(received.getHeader(IdentityHeaders.DELEGATED_USER)).isNull();
        assertThat(received.getHeader(IdentityHeaders.PRINCIPAL_TYPE)).isNull();
    }

    /**
     * DEC-03 is still in force, but only for the channel that still uses a
     * header: a service token. Before the "Sesion en Cookies" spec this was
     * tested with a person token - it no longer applies, because a person token
     * via header is exactly what decision 3 rejects (see the test below). With
     * the fu_at cookie there is no incoming Authorization to forward: there is
     * nothing to verify there, which is why there is no test asserting "it
     * arrives empty" - asserting the absence of a header is not an interesting
     * property of the system.
     */
    @Test
    void the_original_Authorization_of_a_SERVICE_token_is_FORWARDED_to_the_destination()
            throws InterruptedException {
        // DEC-03: it enables internal zero-trust. It does not relax anti-spoofing:
        // the token is signed, the X-* headers are not.
        String token = serviceToken();
        client.get().uri("/api/users/profile/x").header("Authorization", "Bearer " + token)
                .exchange().expectStatus().isOk();

        assertThat(lastRequestToDestination().getHeader("Authorization")).isEqualTo("Bearer " + token);
    }

    /**
     * Decision 3 of the "Sesion en Cookies" spec - final state of the cutover:
     * a person token put by hand into the header no longer works, not even if
     * it is perfectly valid. It is the closing of the loophole the migration
     * left half-way: a stolen person token (XSS, log, whatever) stops being
     * usable via header.
     */
    @Test
    void a_PERSON_token_via_header_is_rejected_even_if_valid() {
        UUID u = UUID.randomUUID();
        client.get().uri("/api/users/me")
                .header("Authorization", "Bearer " + tokenFor(u))
                .exchange().expectStatus().isUnauthorized();
    }

    @Test
    void the_traceparent_reaches_the_destination() throws InterruptedException {
        String traceparent = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";
        client.get().uri("/api/users/me")
                .cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, tokenFor(UUID.randomUUID()))
                .header("traceparent", traceparent)
                .exchange().expectStatus().isOk();

        assertThat(lastRequestToDestination().getHeader("traceparent")).isEqualTo(traceparent);
    }

    @Test
    void a_zero_trace_id_is_replaced_and_X_Request_Id_is_preserved_downstream()
            throws InterruptedException {
        String requestId = "caller-request-123";
        client.get().uri("/api/users/me")
                .cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, tokenFor(UUID.randomUUID()))
                .header("traceparent", "00-00000000000000000000000000000000-00f067aa0ba902b7-01")
                .header(IdentityHeaders.REQUEST_ID, requestId)
                .exchange().expectStatus().isOk();

        RecordedRequest received = lastRequestToDestination();
        assertThat(received.getHeader("traceparent"))
                .matches("00-(?!0{32})[0-9a-f]{32}-(?!0{16})[0-9a-f]{16}-0[01]");
        assertThat(received.getHeader(IdentityHeaders.REQUEST_ID)).isEqualTo(requestId);
    }
}
