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

/** Pins the platform-account access to the LLM admin prefix and nothing else under /api/llm. */
class LlmGatewayAccessIT extends AbstractGatewayTest {

    private static final String ADMIN_CONSUMPTION = "/api/llm/admin/consumption";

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
}
