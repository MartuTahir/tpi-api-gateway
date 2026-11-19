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

import static org.assertj.core.api.Assertions.assertThat;

/** Pins the platform-only Backoffice global audit route at the gateway boundary. */
class BackofficeGatewayAccessIT extends AbstractGatewayTest {

    private static final String AUDIT = "/api/backoffice/audit";

    @Autowired
    private ReactiveStringRedisTemplate redis;

    @Test
    void a_platform_account_reaches_global_audit_without_an_organization_claim() throws InterruptedException {
        UUID userId = UUID.randomUUID();
        String sid = "sid-backoffice-platform";
        seedSession(redis, userId, sid);

        client.get().uri(AUDIT)
                .cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE,
                        TokenFactory.person(userId, sid, builder -> builder.claim("roles", List.of("ADMIN"))))
                .exchange().expectStatus().isOk();

        RecordedRequest received = lastRequestToDestination();
        assertThat(received.getPath()).isEqualTo(AUDIT);
        assertThat(received.getHeader(IdentityHeaders.USER_ID)).isEqualTo(userId.toString());
        assertThat(received.getHeader(IdentityHeaders.ORGANIZATION_ID)).isNull();
    }

    @Test
    void an_organization_admin_reaches_backoffice_for_its_platform_only_resource_check()
            throws InterruptedException {
        UUID userId = UUID.randomUUID();
        String sid = "sid-backoffice-organization";
        String organizationId = "11111111-1111-1111-1111-111111111111";
        seedSession(redis, userId, sid);
        seedOrganizationStatus(redis, organizationId, "ACTIVE");

        client.get().uri(AUDIT)
                .cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE,
                        TokenFactory.person(userId, sid, builder -> {
                            builder.claim("roles", List.of("ADMIN"));
                            builder.claim("org_id", organizationId);
                        }))
                .exchange().expectStatus().isOk();

        RecordedRequest received = lastRequestToDestination();
        assertThat(received.getPath()).isEqualTo(AUDIT);
        assertThat(received.getHeader(IdentityHeaders.ORGANIZATION_ID)).isEqualTo(organizationId);
        assertThat(received.getHeader(IdentityHeaders.USER_ROLES)).isEqualTo("ADMIN");
    }
}
