package ar.edu.utn.frc.tup.p4.apigateway.repository;

import ar.edu.utn.frc.tup.p4.apigateway.repository.impl.AuthoritySessionRepository;
import ar.edu.utn.frc.tup.p4.apigateway.security.SessionValidator;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.test.StepVerifier;

import java.io.IOException;
import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Exercises the actual HTTP protocol and synthetic JWT-to-session decision. */
class AuthoritySessionRepositoryTest {
    private MockWebServer server;
    private AuthoritySessionRepository repository;
    private String user;
    private String sid;

    @BeforeEach
    void setup() throws IOException {
        server = new MockWebServer();
        server.start();
        repository = new AuthoritySessionRepository(WebClient.builder().baseUrl(server.url("/").toString()).build(),
                Duration.ofSeconds(2));
        user = UUID.randomUUID().toString();
        sid = UUID.randomUUID().toString();
    }

    @AfterEach
    void cleanup() throws IOException {
        server.shutdown();
    }

    @Test
    void onlyHttp200WithStrictV1TypesCanAuthorize() {
        for (int status : new int[]{201, 202, 204, 301, 302, 307, 308, 400, 401, 403, 404, 500, 503}) {
            server.enqueue(new MockResponse().setResponseCode(status).setHeader("Location", "/redirected")
                    .setHeader("Content-Type", "application/json").setBody("{\"version\":1,\"active\":true}"));
            StepVerifier.create(repository.findSession(user, sid))
                    .expectNextMatches(value -> value instanceof SessionRepository.SessionState.Unavailable)
                    .verifyComplete();
        }
        for (String payload : new String[]{"{\"version\":\"1\",\"active\":true}",
                "{\"version\":1,\"active\":\"true\"}", "{\"version\":1,\"active\":1}",
                "{\"version\":1.5,\"active\":true}", "null", "[]"}) {
            response(payload);
            StepVerifier.create(repository.findSession(user, sid))
                    .expectNextMatches(value -> value instanceof SessionRepository.SessionState.Unavailable)
                    .verifyComplete();
        }
        assertThat(server.getRequestCount()).isEqualTo(19); // No Location is followed.
    }

    @Test
    void deadlineFailsClosed() {
        server.enqueue(new MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.NO_RESPONSE));
        var bounded = new AuthoritySessionRepository(WebClient.builder().baseUrl(server.url("/").toString()).build(),
                Duration.ofMillis(100));
        StepVerifier.create(bounded.findSession(user, sid))
                .expectNextMatches(value -> value instanceof SessionRepository.SessionState.Unavailable)
                .verifyComplete();
    }

    @Test
    void previouslyAcceptedAccessIsDeniedOnTheVeryNextAdmission() throws InterruptedException {
        response("{\"version\":1,\"active\":true}");
        response("{\"version\":1,\"active\":false}");
        var validator = new SessionValidator(repository);
        var jwt = Jwt.withTokenValue("synthetic").header("alg", "RS256")
                .subject(user).claim("type", "user").claim("sid", sid).build();
        StepVerifier.create(validator.verify(jwt)).expectNext(SessionValidator.Decision.VALID).verifyComplete();
        StepVerifier.create(validator.verify(jwt)).expectNext(SessionValidator.Decision.CLOSED).verifyComplete();
        assertThat(server.takeRequest().getPath()).isEqualTo("/internal/session-admission/v1/" + user + "/" + sid);
        assertThat(server.takeRequest().getHeader("Authorization")).isNull();
    }

    @Test
    void serverOutageIsUnverifiableRatherThanCachedAcceptance() {
        response("{\"version\":1,\"active\":true}");
        server.enqueue(new MockResponse().setResponseCode(503));
        StepVerifier.create(repository.findSession(user, sid))
                .expectNextMatches(value -> value instanceof SessionRepository.SessionState.Active).verifyComplete();
        StepVerifier.create(repository.findSession(user, sid))
                .expectNextMatches(value -> value instanceof SessionRepository.SessionState.Unavailable).verifyComplete();
    }

    @Test
    void malformedOrFutureContractsFailClosed() {
        for (String payload : new String[]{"{}", "{\"version\":2,\"active\":true}", "", "invalid"}) {
            response(payload);
            StepVerifier.create(repository.findSession(user, sid))
                    .expectNextMatches(value -> value instanceof SessionRepository.SessionState.Unavailable)
                    .verifyComplete();
        }
    }

    @Test
    void invalidIdentifiersCannotReachAnotherSessionsNamespace() {
        StepVerifier.create(repository.findSession(user, "../foreign"))
                .expectNextMatches(value -> value instanceof SessionRepository.SessionState.Absent).verifyComplete();
        assertThat(server.getRequestCount()).isZero();
    }

    private void response(String payload) {
        server.enqueue(new MockResponse().setHeader("Content-Type", "application/json").setBody(payload));
    }
}
