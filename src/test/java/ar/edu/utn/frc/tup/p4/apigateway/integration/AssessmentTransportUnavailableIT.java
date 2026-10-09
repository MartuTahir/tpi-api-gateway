package ar.edu.utn.frc.tup.p4.apigateway.integration;

import ar.edu.utn.frc.tup.p4.apigateway.constants.ErrorTypes;
import ar.edu.utn.frc.tup.p4.apigateway.support.AbstractGatewayTest;
import ar.edu.utn.frc.tup.p4.apigateway.support.TokenFactory;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@TestPropertySource(properties = "assessment.transport.test-profile=unavailable")
class AssessmentTransportUnavailableIT extends AbstractGatewayTest {

    private static final String SERVICE_ID = "practical-challenge-service";
    private static final String GIT_PATH = "/api/practical-challenge/assessment/git/info/refs?service=git-upload-pack";

    @DynamicPropertySource
    public static void properties(DynamicPropertyRegistry registry) {
        AbstractGatewayTest.properties(registry);
        registry.add("spring.cloud.discovery.client.simple.instances.practical-challenge-service[0].uri",
                () -> "http://127.0.0.1:1");
    }

    @Test
    void connection_refusal_returns_gateway_upstream_unavailable_with_retry_after() throws Exception {
        client.get().uri(GIT_PATH)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TokenFactory.service(
                        "assessment-client", SERVICE_ID, "assessment.git"))
                .exchange()
                .expectStatus().isEqualTo(503)
                .expectHeader().exists(HttpHeaders.RETRY_AFTER)
                .expectHeader().contentType("application/problem+json")
                .expectBody().jsonPath("$.type").isEqualTo(ErrorTypes.GATEWAY_UPSTREAM_UNAVAILABLE.toString());

        assertThat(DESTINATION.takeRequest(100, TimeUnit.MILLISECONDS)).isNull();
    }
}
