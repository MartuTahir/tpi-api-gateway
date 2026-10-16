package ar.edu.utn.frc.tup.p4.apigateway.integration;

import ar.edu.utn.frc.tup.p4.apigateway.constants.ErrorTypes;
import ar.edu.utn.frc.tup.p4.apigateway.security.CookieOrHeaderBearerConverter;
import ar.edu.utn.frc.tup.p4.apigateway.support.AbstractGatewayTest;
import ar.edu.utn.frc.tup.p4.apigateway.support.TokenFactory;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.test.context.TestPropertySource;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@TestPropertySource(properties = {
        "gateway.organizations.tup-organization-id=11111111-1111-1111-1111-111111111111",
        "gateway.organizations.enabled-services.11111111-1111-1111-1111-111111111111[0]=*",
        "gateway.organizations.enabled-services.aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa[0]=users"
})
class OrganizationServiceGateIT extends AbstractGatewayTest {

    private static final String TUP_ID = "11111111-1111-1111-1111-111111111111";
    private static final String CONFIGURED_ORG_ID = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";

    @Autowired ReactiveStringRedisTemplate redis;

    @Test
    void TUP_can_use_every_allowlisted_service_segment() throws InterruptedException {
        call("/api/cursos/resource", TUP_ID).expectStatus().isOk();

        assertThat(lastRequestToDestination().getPath()).isEqualTo("/api/cursos/resource");
    }

    @Test
    void an_organization_can_use_only_its_configured_service_segments() throws InterruptedException {
        call("/api/users/me", CONFIGURED_ORG_ID).expectStatus().isOk();

        assertThat(lastRequestToDestination().getPath()).isEqualTo("/api/users/me");
        call("/api/cursos/resource", CONFIGURED_ORG_ID)
                .expectStatus().isNotFound()
                .expectHeader().contentType("application/problem+json")
                .expectBody()
                .jsonPath("$.type").isEqualTo(ErrorTypes.ROUTE_NOT_FOUND.toString());
    }

    @Test
    void an_unlisted_organization_is_closed_by_default() {
        call("/api/users/me", UUID.randomUUID().toString())
                .expectStatus().isNotFound()
                .expectHeader().contentType("application/problem+json")
                .expectBody()
                .jsonPath("$.type").isEqualTo(ErrorTypes.ROUTE_NOT_FOUND.toString());
    }

    @Test
    void a_token_without_org_id_keeps_the_current_behavior() throws InterruptedException {
        UUID userId = UUID.randomUUID();
        seedSession(redis, userId, "sid-1");
        client.get().uri("/api/cursos/resource")
                .cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE,
                        TokenFactory.person(userId, "sid-1"))
                .exchange().expectStatus().isOk();

        assertThat(lastRequestToDestination().getPath()).isEqualTo("/api/cursos/resource");
    }

    private org.springframework.test.web.reactive.server.WebTestClient.ResponseSpec call(
            String path, String organizationId) {
        UUID userId = UUID.randomUUID();
        seedSession(redis, userId, "sid-1");
        String token = TokenFactory.person(userId, "sid-1",
                builder -> builder.claim("org_id", organizationId));
        return client.get().uri(path)
                .cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, token)
                .exchange();
    }
}
