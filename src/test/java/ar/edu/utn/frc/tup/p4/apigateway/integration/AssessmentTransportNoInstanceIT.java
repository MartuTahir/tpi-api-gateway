package ar.edu.utn.frc.tup.p4.apigateway.integration;

import ar.edu.utn.frc.tup.p4.apigateway.constants.ErrorTypes;
import ar.edu.utn.frc.tup.p4.apigateway.support.AbstractGatewayTest;
import ar.edu.utn.frc.tup.p4.apigateway.support.TokenFactory;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.TestPropertySource;

import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@TestPropertySource(properties = {
        "gateway.assessment-transport.sse-enabled=true",
        "gateway.assessment-transport.sse-path=/api/practical-challenge/assessment/ai/events/**"
})
class AssessmentTransportNoInstanceIT extends AbstractGatewayTest {

    private static final String SERVICE_ID = "practical-challenge-service";
    private static final String GIT_PATH = "/api/practical-challenge/assessment/git/info/refs?service=git-upload-pack";
    private static final String SSE_PATH = "/api/practical-challenge/assessment/ai/events/session-1";

    @Test
    void empty_discovery_maps_git_and_sse_requests_to_upstream_unavailable() throws Exception {
        String token = TokenFactory.service("assessment-client", SERVICE_ID, "assessment.git assessment.ai");

        assertUnavailable(GIT_PATH, token);
        assertUnavailable(SSE_PATH, token);

        assertThat(DESTINATION.takeRequest(100, TimeUnit.MILLISECONDS)).isNull();
    }

    private void assertUnavailable(String path, String token) {
        client.get().uri(path)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .exchange()
                .expectStatus().isEqualTo(503)
                .expectHeader().exists(HttpHeaders.RETRY_AFTER)
                .expectHeader().contentType("application/problem+json")
                .expectBody().jsonPath("$.type").isEqualTo(ErrorTypes.GATEWAY_UPSTREAM_UNAVAILABLE.toString())
                .jsonPath("$.code").isEqualTo("GATEWAY_UPSTREAM_UNAVAILABLE");
    }
}
