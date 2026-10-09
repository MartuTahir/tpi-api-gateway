package ar.edu.utn.frc.tup.p4.apigateway.integration;

import ar.edu.utn.frc.tup.p4.apigateway.constants.IdentityHeaders;
import ar.edu.utn.frc.tup.p4.apigateway.security.CookieOrHeaderBearerConverter;
import ar.edu.utn.frc.tup.p4.apigateway.support.AbstractGatewayTest;
import ar.edu.utn.frc.tup.p4.apigateway.support.TokenFactory;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class AssessmentAuthenticationIT extends AbstractGatewayTest {

    @DynamicPropertySource
    public static void properties(DynamicPropertyRegistry registry) {
        AbstractGatewayTest.properties(registry);
        AbstractGatewayTest.practicalChallengeProperties(registry);
    }

    private static final String SERVICE_ID = "practical-challenge-service";
    private static final String PATH = "/api/practical-challenge/assessment/ingest";

    @Autowired ReactiveStringRedisTemplate redis;

    @Test
    void minimal_assessment_token_without_roles_reaches_only_its_destination_headers()
            throws InterruptedException {
        UUID attemptId = UUID.randomUUID();
        String token = assessmentToken(attemptId, SERVICE_ID, "assessment.ingest assessment.git");
        seedAttempt(attemptId);

        client.get().uri(PATH)
                .header("Authorization", "Bearer " + token)
                .headers(headers -> IdentityHeaders.RESERVED.forEach(name ->
                        headers.put(name, List.of("forged-first", "forged-second"))))
                .exchange().expectStatus().isOk();

        RecordedRequest received = lastRequestToDestination();
        assertThat(received.getHeader(IdentityHeaders.PRINCIPAL_TYPE)).isEqualTo("assessment");
        assertThat(received.getHeader(IdentityHeaders.ATTEMPT_ID)).isEqualTo(attemptId.toString());
        assertThat(received.getHeader(IdentityHeaders.ASSESSMENT_SCOPES))
                .isEqualTo("assessment.ingest,assessment.git");
        assertThat(received.getHeader("Authorization")).isEqualTo("Bearer " + token);
        assertThat(received.getPath()).isEqualTo(PATH);
        assertOnlyHeaders(received, IdentityHeaders.PRINCIPAL_TYPE, IdentityHeaders.ATTEMPT_ID,
                IdentityHeaders.ASSESSMENT_SCOPES);
    }

    @Test
    void assessment_cookie_is_rejected_even_when_the_attempt_key_exists() throws InterruptedException {
        UUID attemptId = UUID.randomUUID();
        seedAttempt(attemptId);

        client.get().uri(PATH)
                .cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE,
                        assessmentToken(attemptId, SERVICE_ID, "assessment.ingest"))
                .exchange().expectStatus().isUnauthorized()
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody().jsonPath("$.type").value(type ->
                        assertThat((String) type).endsWith("/not-authenticated"));

        assertNoDestinationRequest();
    }

    @Test
    void assessment_header_wins_over_a_stale_cookie() throws InterruptedException {
        UUID attemptId = UUID.randomUUID();
        seedAttempt(attemptId);

        client.get().uri(PATH)
                .header("Authorization", "Bearer " + assessmentToken(
                        attemptId, SERVICE_ID, "assessment.ingest"))
                .cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, "stale-cookie-value")
                .exchange().expectStatus().isOk();

        assertThat(lastRequestToDestination().getHeader(IdentityHeaders.ATTEMPT_ID))
                .isEqualTo(attemptId.toString());
    }

    @Test
    void assessment_for_another_audience_is_rejected_with_401() throws InterruptedException {
        UUID attemptId = UUID.randomUUID();
        seedAttempt(attemptId);

        client.get().uri(PATH)
                .header("Authorization", "Bearer " + assessmentToken(
                        attemptId, "users-service", "assessment.ingest"))
                .exchange().expectStatus().isUnauthorized()
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody().jsonPath("$.type").value(type ->
                        assertThat((String) type).endsWith("/not-authenticated"))
                .jsonPath("$.instance").isEqualTo(PATH)
                .jsonPath("$.request_id").exists();

        assertNoDestinationRequest();
    }

    @Test
    void absent_attempt_key_returns_assessment_revoked_401() throws InterruptedException {
        UUID attemptId = UUID.randomUUID();

        client.get().uri(PATH)
                .header("Authorization", "Bearer " + assessmentToken(
                        attemptId, SERVICE_ID, "assessment.ingest"))
                .exchange().expectStatus().isUnauthorized()
                .expectBody().jsonPath("$.type").value(type ->
                        assertThat((String) type).endsWith("/assessment-revoked"))
                .jsonPath("$.title").isEqualTo("Intento revocado")
                .jsonPath("$.detail").isEqualTo("El intento ya no está activo.")
                .jsonPath("$.instance").isEqualTo(PATH)
                .jsonPath("$.request_id").doesNotExist();

        assertNoDestinationRequest();
    }

    @Test
    void deleting_a_live_key_revokes_the_next_request_and_a_new_key_is_immediately_accepted()
            throws InterruptedException {
        UUID attemptId = UUID.randomUUID();
        String token = assessmentToken(attemptId, SERVICE_ID, "assessment.ingest");
        seedAttempt(attemptId);

        client.get().uri(PATH).header("Authorization", "Bearer " + token)
                .exchange().expectStatus().isOk();
        lastRequestToDestination();
        redis.delete("assessment:" + attemptId).block();

        client.get().uri(PATH).header("Authorization", "Bearer " + token)
                .exchange().expectStatus().isUnauthorized()
                .expectBody().jsonPath("$.type").value(type ->
                        assertThat((String) type).endsWith("/assessment-revoked"));
        assertNoDestinationRequest();

        redis.opsForValue().set("assessment:" + attemptId, "bad-value").block();
        client.get().uri(PATH).header("Authorization", "Bearer " + token)
                .exchange().expectStatus().isOk();
        lastRequestToDestination();
    }

    @Test
    void present_key_values_are_not_interpreted_as_expiry_dates() throws InterruptedException {
        UUID attemptId = UUID.randomUUID();
        String token = assessmentToken(attemptId, SERVICE_ID, "assessment.ingest");

        for (String value : List.of("1", "not-an-epoch", "")) {
            redis.opsForValue().set("assessment:" + attemptId, value).block();
            client.get().uri(PATH).header("Authorization", "Bearer " + token)
                    .exchange().expectStatus().isOk();
            lastRequestToDestination();
        }
    }

    @Test
    void malformed_assessment_claims_are_rejected_as_problem_details() {
        UUID attemptId = UUID.randomUUID();
        String token = TokenFactory.assessment(UUID.randomUUID(), attemptId, SERVICE_ID,
                "assessment.ingest", builder -> builder.claim("aid", "not-a-uuid"));

        client.get().uri(PATH).header("Authorization", "Bearer " + token)
                .exchange().expectStatus().isUnauthorized()
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody().jsonPath("$.type").value(type ->
                        assertThat((String) type).endsWith("/not-authenticated"));
    }

    @Test
    void invalid_signature_issuer_and_expiry_are_rejected() {
        UUID attemptId = UUID.randomUUID();
        String token = assessmentToken(attemptId, SERVICE_ID, "assessment.ingest");
        String[] segments = token.split("\\.");
        char replacement = segments[2].charAt(segments[2].length() - 1) == 'A' ? 'B' : 'A';
        segments[2] = segments[2].substring(0, segments[2].length() - 1) + replacement;

        client.get().uri(PATH).header("Authorization", "Bearer " + String.join(".", segments))
                .exchange().expectStatus().isUnauthorized();

        String wrongIssuer = TokenFactory.assessment(UUID.randomUUID(), attemptId,
                SERVICE_ID, "assessment.ingest", builder -> builder.issuer("other-issuer"));
        client.get().uri(PATH).header("Authorization", "Bearer " + wrongIssuer)
                .exchange().expectStatus().isUnauthorized();

        String expired = TokenFactory.assessment(UUID.randomUUID(), attemptId,
                SERVICE_ID, "assessment.ingest", builder -> builder.expirationTime(
                        Date.from(Instant.now().minusSeconds(120))));
        client.get().uri(PATH).header("Authorization", "Bearer " + expired)
                .exchange().expectStatus().isUnauthorized();
    }

    @Test
    void redis_unavailable_returns_503_and_recovers_without_a_cache_delay() throws InterruptedException {
        UUID attemptId = UUID.randomUUID();
        String token = assessmentToken(attemptId, SERVICE_ID, "assessment.ingest");
        seedAttempt(attemptId);

        client.get().uri(PATH).header("Authorization", "Bearer " + token)
                .exchange().expectStatus().isOk();
        lastRequestToDestination();

        var docker = REDIS.getDockerClient();
        docker.pauseContainerCmd(REDIS.getContainerId()).exec();
        try {
            client.get().uri(PATH).header("Authorization", "Bearer " + token)
                    .exchange().expectStatus().isEqualTo(503)
                    .expectHeader().valueEquals("Retry-After", "5")
                    .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                    .expectBody().jsonPath("$.type").value(type ->
                            assertThat((String) type).endsWith("/service-unavailable"))
                    .jsonPath("$.title").isEqualTo("No se pudo verificar el intento")
                    .jsonPath("$.detail").isEqualTo("Intentá nuevamente en unos segundos.")
                    .jsonPath("$.instance").isEqualTo(PATH)
                    .jsonPath("$.request_id").doesNotExist();
            assertNoDestinationRequest();
        } finally {
            docker.unpauseContainerCmd(REDIS.getContainerId()).exec();
        }

        client.get().uri(PATH).header("Authorization", "Bearer " + token)
                .exchange().expectStatus().isOk();
        lastRequestToDestination();
    }

    private String assessmentToken(UUID attemptId, String audience, String scopes) {
        return TokenFactory.assessment(UUID.randomUUID(), attemptId, audience, scopes);
    }

    private void seedAttempt(UUID attemptId) {
        redis.opsForValue().set("assessment:" + attemptId, "1791547200").block();
    }

    private void assertNoDestinationRequest() throws InterruptedException {
        assertThat(AbstractGatewayTest.DESTINATION.takeRequest(100, TimeUnit.MILLISECONDS)).isNull();
    }

    private void assertOnlyHeaders(RecordedRequest request, String... expectedHeaders) {
        List<String> expected = List.of(expectedHeaders);
        for (String header : IdentityHeaders.RESERVED) {
            if (expected.contains(header)) {
                assertThat(request.getHeaders().values(header)).hasSize(1);
            } else {
                assertThat(request.getHeaders().values(header)).isEmpty();
            }
        }
    }
}
