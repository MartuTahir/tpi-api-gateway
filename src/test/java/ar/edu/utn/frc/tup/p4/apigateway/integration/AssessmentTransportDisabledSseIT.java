package ar.edu.utn.frc.tup.p4.apigateway.integration;

import ar.edu.utn.frc.tup.p4.apigateway.support.AbstractGatewayTest;
import ar.edu.utn.frc.tup.p4.apigateway.support.TokenFactory;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@TestPropertySource(properties = {
        "gateway.assessment-transport.sse-enabled=false",
        "gateway.assessment-transport.sse-path=/api/practical-challenge/assessment/ai/events/**"
})
class AssessmentTransportDisabledSseIT extends AbstractGatewayTest {

    private static final String SERVICE_ID = "practical-challenge-service";
    private static final String SSE_PATH = "/api/practical-challenge/assessment/ai/events/session-1";

    @DynamicPropertySource
    public static void properties(DynamicPropertyRegistry registry) {
        AbstractGatewayTest.properties(registry);
        registry.add("spring.cloud.discovery.client.simple.instances.practical-challenge-service[0].uri",
                () -> "http://localhost:" + DESTINATION.getPort());
    }

    @Test
    void configured_but_disabled_sse_path_returns_authenticated_not_found_without_dispatch() throws Exception {
        String token = TokenFactory.service("assessment-client", SERVICE_ID, "assessment.ai");

        client.get().uri(SSE_PATH)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .exchange()
                .expectStatus().isNotFound();

        assertThat(DESTINATION.takeRequest(100, TimeUnit.MILLISECONDS)).isNull();
    }
}
