package ar.edu.utn.frc.tup.p4.apigateway.integration;

import ar.edu.utn.frc.tup.p4.apigateway.constants.IdentityHeaders;
import ar.edu.utn.frc.tup.p4.apigateway.config.properties.TeacherGitTransportProperties;
import ar.edu.utn.frc.tup.p4.apigateway.ratelimit.impl.RedisTeacherGitExchangeRateLimiter;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import reactor.core.publisher.Mono;
import java.time.Duration;
import static org.mockito.Mockito.doReturn;
import static org.mockito.ArgumentMatchers.anyString;
import ar.edu.utn.frc.tup.p4.apigateway.security.CookieOrHeaderBearerConverter;
import ar.edu.utn.frc.tup.p4.apigateway.support.AbstractGatewayTest;
import ar.edu.utn.frc.tup.p4.apigateway.support.TokenFactory;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.RecordedRequest;
import okio.Buffer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * HTTP acceptance for the teacher local-Git desktop integration. Every request
 * goes through the production Security chain, guards, route locator and
 * filters; MockWebServer is only the destination.
 */
@TestPropertySource(properties = {
        "gateway.variants.enabled=true",
        "gateway.variants.hints=ramiro"
})
class TeacherGitGatewayIT extends AbstractGatewayTest {

    private static final String CHALLENGE = "11111111-1111-4111-8111-111111111111";
    private static final String REPO = "/api/practical-challenge/challenges/" + CHALLENGE
            + "/git-local/repository.git";
    private static final String EXCHANGE = "/api/practical-challenge/git-local/bootstrap/exchange";
    private static final String MANAGEMENT = "/api/practical-challenge/challenges/" + CHALLENGE
            + "/git-local/authorizations";
    private static final String BASIC = "Basic " + Base64.getEncoder()
            .encodeToString("teacher-git:opaque-device-secret".getBytes(StandardCharsets.UTF_8));
    private static final String GIT_METADATA = "gateway.teacher-git-transport";

    @MockitoSpyBean
    TeacherGitTransportProperties transportProperties;

    @MockitoSpyBean
    RedisTeacherGitExchangeRateLimiter exchangeLimiter;

    @Autowired
    RouteLocator routeLocator;

    @Autowired
    ReactiveStringRedisTemplate redis;

    @DynamicPropertySource
    public static void properties(DynamicPropertyRegistry registry) {
        AbstractGatewayTest.properties(registry);
        AbstractGatewayTest.practicalChallengeProperties(registry);
    }

    @AfterEach
    void restoreDestination() {
        redis.delete(redis.keys("gateway:teacher-git:exchange:*")).block();
        DESTINATION.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                return new MockResponse().setResponseCode(200).setBody("ok");
            }
        });
    }

    /**
     * A teacher is an organization person: the browser token carries org_id and
     * the organization is ACTIVE. Without the claim the organization guard
     * answers 404 on practical-challenge routes before they are routed.
     */
    private String teacherToken(UUID userId, String sid) {
        seedOrganizationStatus(redis, TEST_ORGANIZATION_ID, "ACTIVE");
        return TokenFactory.person(userId, sid,
                builder -> builder.claim("org_id", TEST_ORGANIZATION_ID));
    }

    private void destinationResponds(MockResponse response) {
        DESTINATION.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                return response;
            }
        });
    }

    @Test
    void exchange_is_anonymous_preserves_text_plain_and_no_store_and_strips_spoofed_identity() throws Exception {
        destinationResponds(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.TEXT_PLAIN_VALUE)
                .setHeader(HttpHeaders.CACHE_CONTROL, "no-store")
                .setBody("opaque-bearer"));

        client.post().uri(EXCHANGE)
                .header(HttpHeaders.ACCEPT, MediaType.TEXT_PLAIN_VALUE)
                .header(HttpHeaders.AUTHORIZATION, "Bearer stale-browser-token")
                .header(IdentityHeaders.USER_ID, "spoofed-user")
                .header(IdentityHeaders.PRINCIPAL_TYPE, "user")
                .header("X-Forwarded-For", "198.51.100.99, 203.0.113.24")
                .cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, "not-a-jwt")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"bootstrap_code\":\"one-use\"}")
                .exchange()
                .expectStatus().isOk()
                .expectHeader().contentType(MediaType.TEXT_PLAIN)
                .expectHeader().valueEquals(HttpHeaders.CACHE_CONTROL, "no-store")
                .expectBody(String.class).isEqualTo("opaque-bearer");

        RecordedRequest received = lastRequestToDestination();
        assertThat(received.getMethod()).isEqualTo("POST");
        assertThat(received.getPath()).isEqualTo(EXCHANGE);
        assertThat(received.getHeader(HttpHeaders.ACCEPT)).isEqualTo(MediaType.TEXT_PLAIN_VALUE);
        assertThat(received.getHeader(HttpHeaders.AUTHORIZATION)).isEqualTo("Bearer stale-browser-token");
        assertThat(received.getHeader(IdentityHeaders.USER_ID)).isNull();
        assertThat(received.getHeader(IdentityHeaders.PRINCIPAL_TYPE)).isNull();
        assertThat(received.getHeader("X-Forwarded-For")).isEqualTo("203.0.113.24");
        assertThat(received.getBody().readUtf8()).isEqualTo("{\"bootstrap_code\":\"one-use\"}");
    }

    @Test
    void git_get_with_basic_and_a_stale_cookie_reaches_the_service_with_git_headers_intact() throws Exception {
        byte[] body = new byte[] {0, 1, 2, (byte) 0xFF, 10, 0, 42};
        destinationResponds(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, "application/x-git-upload-pack-advertisement")
                .setHeader(HttpHeaders.CACHE_CONTROL, "no-store")
                .setBody(new Buffer().write(body)));

        String infoRefs = REPO + "/info/refs?service=git-upload-pack";
        client.get().uri(infoRefs)
                .header(HttpHeaders.AUTHORIZATION, BASIC)
                .header(HttpHeaders.ACCEPT, "application/x-git-upload-pack-advertisement")
                .header("X-Tpi-Variant", "ramiro")
                .header(IdentityHeaders.USER_ID, "spoofed-user")
                .header("X-Forwarded-For", "198.51.100.99, 203.0.113.24")
                .cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, "not-a-jwt")
                .exchange()
                .expectStatus().isOk()
                .expectHeader().contentType("application/x-git-upload-pack-advertisement")
                .expectHeader().valueEquals(HttpHeaders.CACHE_CONTROL, "no-store")
                .expectHeader().doesNotExist("X-Tpi-Served-By")
                .expectBody(byte[].class).isEqualTo(body);

        RecordedRequest received = lastRequestToDestination();
        assertThat(received.getMethod()).isEqualTo("GET");
        assertThat(received.getPath()).isEqualTo(infoRefs);
        assertThat(received.getHeader(HttpHeaders.AUTHORIZATION)).isEqualTo(BASIC);
        assertThat(received.getHeader(HttpHeaders.ACCEPT))
                .isEqualTo("application/x-git-upload-pack-advertisement");
        assertThat(received.getHeader(IdentityHeaders.USER_ID)).isNull();
        assertThat(received.getHeader("X-Tpi-Variant")).isNull();
        assertThat(received.getHeader("X-Forwarded-For")).isEqualTo("203.0.113.24");
    }

    @Test
    void git_post_streams_the_body_and_preserves_content_type_status_and_body() throws Exception {
        byte[] requestBytes = new byte[] {0, 9, (byte) 0xFE, 0, 99, 10};
        byte[] responseBytes = new byte[] {1, 2, 3, 0, 4};
        destinationResponds(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, "application/x-git-receive-pack-result")
                .setBody(new Buffer().write(responseBytes)));

        String receivePack = REPO + "/git-receive-pack";
        client.post().uri(receivePack)
                .header(HttpHeaders.AUTHORIZATION, BASIC)
                .contentType(MediaType.parseMediaType("application/x-git-receive-pack-request"))
                .bodyValue(requestBytes)
                .exchange()
                .expectStatus().isOk()
                .expectHeader().contentType("application/x-git-receive-pack-result")
                .expectBody(byte[].class).isEqualTo(responseBytes);

        RecordedRequest received = lastRequestToDestination();
        assertThat(received.getMethod()).isEqualTo("POST");
        assertThat(received.getPath()).isEqualTo(receivePack);
        assertThat(received.getBody().readByteArray()).containsExactly(requestBytes);
        assertThat(received.getHeader(HttpHeaders.CONTENT_TYPE))
                .isEqualTo("application/x-git-receive-pack-request");
        assertThat(received.getHeader(HttpHeaders.AUTHORIZATION)).isEqualTo(BASIC);
    }

    @Test
    void upstream_401_challenge_error_body_and_no_store_pass_through_unchanged() throws Exception {
        destinationResponds(new MockResponse().setResponseCode(401)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.TEXT_PLAIN_VALUE)
                .setHeader(HttpHeaders.CACHE_CONTROL, "no-store")
                .setHeader(HttpHeaders.WWW_AUTHENTICATE, "Basic realm=\"practical-challenge-git\"")
                .setBody("credential rejected"));

        client.get().uri(REPO + "/info/refs?service=git-receive-pack")
                .header(HttpHeaders.AUTHORIZATION, BASIC)
                .exchange()
                .expectStatus().isUnauthorized()
                .expectHeader().valueEquals(HttpHeaders.WWW_AUTHENTICATE,
                        "Basic realm=\"practical-challenge-git\"")
                .expectHeader().valueEquals(HttpHeaders.CACHE_CONTROL, "no-store")
                .expectBody(String.class).isEqualTo("credential rejected");

        lastRequestToDestination();
    }

    @ParameterizedTest(name = "{0} {1} requires a browser token")
    @CsvSource({
            "GET,    /api/practical-challenge/challenges/11111111-1111-4111-8111-111111111111/git-local/authorizations",
            "POST,   /api/practical-challenge/challenges/11111111-1111-4111-8111-111111111111/git-local/authorizations",
            "DELETE, /api/practical-challenge/challenges/11111111-1111-4111-8111-111111111111/git-local/authorizations/22222222-2222-4222-8222-222222222222"
    })
    void teacher_authorization_management_rejects_anonymous_and_basic_without_a_session(String method, String path)
            throws Exception {
        expectManagementRejected(method, path, false);
        expectManagementRejected(method, path, true);

        assertThat(DESTINATION.takeRequest(100, TimeUnit.MILLISECONDS)).isNull();
    }

    private void expectManagementRejected(String method, String path, boolean basic) {
        if (HttpMethod.POST.matches(method)) {
            var post = client.post().uri(path).contentType(MediaType.APPLICATION_JSON);
            if (basic) {
                post = post.header(HttpHeaders.AUTHORIZATION, BASIC);
            }
            post.bodyValue("{\"device_label\":\"Notebook\"}").exchange().expectStatus().isUnauthorized();
            return;
        }
        var request = client.method(HttpMethod.valueOf(method)).uri(path);
        if (basic) {
            request = request.header(HttpHeaders.AUTHORIZATION, BASIC);
        }
        request.exchange().expectStatus().isUnauthorized();
    }

    @Test
    void teacher_authorization_management_propagates_a_valid_browser_identity() throws Exception {
        UUID userId = UUID.randomUUID();
        String sid = "sid-teacher-management";
        seedSession(redis, userId, sid);
        String token = teacherToken(userId, sid);

        client.get().uri(MANAGEMENT)
                .cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, token)
                .exchange().expectStatus().isOk();
        assertManagementIdentity(lastRequestToDestination(), userId, sid, "GET", MANAGEMENT);

        client.post().uri(MANAGEMENT)
                .cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, token)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"device_label\":\"Notebook\"}")
                .exchange().expectStatus().isOk();
        assertManagementIdentity(lastRequestToDestination(), userId, sid, "POST", MANAGEMENT);

        String delete = MANAGEMENT + "/22222222-2222-4222-8222-222222222222";
        client.delete().uri(delete)
                .cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, token)
                .exchange().expectStatus().isOk();
        assertManagementIdentity(lastRequestToDestination(), userId, sid, "DELETE", delete);
    }

    private void assertManagementIdentity(RecordedRequest received, UUID userId, String sid,
                                          String method, String path) {
        assertThat(received.getMethod()).isEqualTo(method);
        assertThat(received.getPath()).isEqualTo(path);
        assertThat(received.getHeader(IdentityHeaders.PRINCIPAL_TYPE)).isEqualTo("user");
        assertThat(received.getHeader(IdentityHeaders.USER_ID)).isEqualTo(userId.toString());
        assertThat(received.getHeader(IdentityHeaders.SESSION_ID)).isEqualTo(sid);
    }

    @Test
    void teacher_authorization_management_preserves_a_backend_503_body() throws Exception {
        UUID userId = UUID.randomUUID();
        String sid = "sid-teacher-management-503";
        seedSession(redis, userId, sid);
        destinationResponds(new MockResponse().setResponseCode(503)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.TEXT_PLAIN_VALUE)
                .setBody("teacher git base url not configured"));

        client.get().uri(MANAGEMENT)
                .cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, teacherToken(userId, sid))
                .exchange()
                .expectStatus().isEqualTo(503)
                .expectHeader().contentType(MediaType.TEXT_PLAIN)
                .expectBody(String.class).isEqualTo("teacher git base url not configured");

        lastRequestToDestination();
    }

    @Test
    void a_stale_cookie_on_a_teacher_management_route_still_answers_401() {
        client.get().uri(MANAGEMENT)
                .cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, "not-a-jwt")
                .exchange().expectStatus().isUnauthorized();
    }

    @ParameterizedTest(name = "{0} {1} is not exempt")
    @CsvSource({
            "GET,  /api/practical-challenge/git-local/bootstrap/exchange",
            "POST, /api/practical-challenge/challenges/11111111-1111-4111-8111-111111111111/git-local/repository.git/info/refs?service=git-upload-pack",
            "GET,  /api/practical-challenge/challenges/11111111-1111-4111-8111-111111111111/git-local/repository.git/git-upload-pack",
            "POST, /api/practical-challenge/challenges/11111111-1111-4111-8111-111111111111/git-local/repository.git/git-upload-pack?service=git-upload-pack",
            "POST, /api/practical-challenge/challenges/11111111-1111-4111-8111-111111111111/git-local/repository.git/git-receive-pack?x=1",
            "GET,  /api/practical-challenge/challenges/11111111-1111-4111-8111-111111111111/git-local/repository.git/info/refs",
            "GET,  /api/practical-challenge/challenges/11111111-1111-4111-8111-111111111111/git-local/repository.git/info/refs?service=git-upload-pack&x=1",
            "GET,  /api/practical-challenge/challenges/11111111-1111-4111-8111-111111111111/git-local/repository.git/info/refs?service=git-upload-pack&service=git-upload-pack",
            "GET,  /api/practical-challenge/challenges/11111111-1111-4111-8111-111111111111/git-local/repository.git/info/refs?service=git-archive",
            "GET,  /api/practical-challenge/challenges/11111111-1111-4111-8111-111111111111/git-local/repository.git/info/refs?SERVICE=git-upload-pack",
            "POST, /api/practical-challenge/challenges/11111111-1111-4111-8111-111111111111/git-local/repository.git/git-receive-pack/extra",
            "POST, /api/practical-challenge/challenges/11111111-1111-4111-8111-111111111111/git-local/repository.git/git-receive-pack;x=1",
            "GET,  /api/practical-challenge/challenges/11111111-1111-4111-8111-111111111111/git-local/repository.git/info/refs/",
            "GET,  /api/practical-challenge/challenges/not-a-uuid/git-local/repository.git/info/refs?service=git-upload-pack",
            "GET,  /api/practical-challenge/challenges/11111111-1111-4111-8111-11111111111A/git-local/repository.git/info/refs?service=git-upload-pack",
            "POST, /api/practical-challenge/git-local/bootstrap/exchange/",
            "POST, /api/practical-challenge/git-local/bootstrap/exchange?x=1"
    })
    void wrong_method_query_or_malformed_path_is_not_exempt(String method, String path) throws Exception {
        client.method(HttpMethod.valueOf(method)).uri(path)
                .header(HttpHeaders.AUTHORIZATION, BASIC)
                .exchange()
                .expectStatus().value(status -> assertThat(status).isIn(400, 401, 404));

        assertThat(DESTINATION.takeRequest(100, TimeUnit.MILLISECONDS)).isNull();
    }

    @ParameterizedTest(name = "{0} {1} reaches the destination without a browser session")
    @MethodSource("exactDesktopRoutes")
    void every_exact_desktop_route_is_exempt_from_browser_authentication(String method, String path)
            throws Exception {
        destinationResponds(new MockResponse().setResponseCode(200).setBody("ok"));

        client.method(HttpMethod.valueOf(method)).uri(path)
                .header(HttpHeaders.AUTHORIZATION, BASIC)
                .header(IdentityHeaders.USER_ID, "spoofed-user")
                .cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, "not-a-jwt")
                .exchange()
                .expectStatus().isOk();

        RecordedRequest received = lastRequestToDestination();
        assertThat(received.getMethod()).isEqualTo(method);
        assertThat(received.getPath()).isEqualTo(path);
        assertThat(received.getHeader(HttpHeaders.AUTHORIZATION)).isEqualTo(BASIC);
        assertThat(received.getHeader(IdentityHeaders.USER_ID)).isNull();
    }

    private static Stream<Arguments> exactDesktopRoutes() {
        return Stream.of(
                Arguments.of("POST", EXCHANGE),
                Arguments.of("GET", REPO + "/info/refs?service=git-upload-pack"),
                Arguments.of("GET", REPO + "/info/refs?service=git-receive-pack"),
                Arguments.of("POST", REPO + "/git-upload-pack"),
                Arguments.of("POST", REPO + "/git-receive-pack"));
    }

    @Test
    void teacher_routes_are_stable_allowlist_gated_and_without_generic_filters() {
        List<Route> routes = routeLocator.getRoutes().collectList().block();

        Route git = routes.stream().filter(route -> "teacher-git".equals(route.getId()))
                .findFirst().orElseThrow();
        Route exchange = routes.stream().filter(route -> "teacher-git-exchange".equals(route.getId()))
                .findFirst().orElseThrow();
        Route management = routes.stream().filter(route -> "teacher-git-authorizations".equals(route.getId()))
                .findFirst().orElseThrow();

        assertThat(git.getUri().toString()).isEqualTo("lb://practical-challenge-service");
        assertThat(exchange.getUri().toString()).isEqualTo("lb://practical-challenge-service");
        assertThat(management.getUri().toString()).isEqualTo("lb://practical-challenge-service");
        assertThat(git.getOrder()).isEqualTo(-3);
        assertThat(exchange.getOrder()).isEqualTo(-3);
        assertThat(management.getOrder()).isEqualTo(-3);
        assertThat(git.getFilters()).isEmpty();
        assertThat(exchange.getFilters()).isEmpty();
        assertThat(management.getFilters()).isEmpty();
        assertThat(git.getMetadata()).containsEntry(GIT_METADATA, "git");
        assertThat(exchange.getMetadata()).containsEntry(GIT_METADATA, "exchange");
        assertThat(management.getMetadata()).containsEntry(GIT_METADATA, "management");
    }

    @Test
    void a_5xx_from_the_destination_is_attempted_once_and_passes_through() throws Exception {
        AtomicInteger attempts = new AtomicInteger();
        DESTINATION.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                attempts.incrementAndGet();
                return new MockResponse().setResponseCode(500).setBody("push failed");
            }
        });

        client.post().uri(REPO + "/git-receive-pack")
                .header(HttpHeaders.AUTHORIZATION, BASIC)
                .contentType(MediaType.parseMediaType("application/x-git-receive-pack-request"))
                .bodyValue(new byte[] {0, 1, 2})
                .exchange()
                .expectStatus().isEqualTo(500)
                .expectBody(String.class).isEqualTo("push failed");

        lastRequestToDestination();
        assertThat(DESTINATION.takeRequest(200, TimeUnit.MILLISECONDS)).isNull();
        assertThat(attempts).hasValue(1);
    }

    @Test
    void a_GET_info_refs_500_is_attempted_once_and_passes_through() throws Exception {
        AtomicInteger attempts = new AtomicInteger();
        DESTINATION.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                attempts.incrementAndGet();
                return new MockResponse().setResponseCode(500).setBody("ref advertisement failed");
            }
        });

        client.get().uri(REPO + "/info/refs?service=git-upload-pack")
                .header(HttpHeaders.AUTHORIZATION, BASIC)
                .exchange()
                .expectStatus().isEqualTo(500)
                .expectBody(String.class).isEqualTo("ref advertisement failed");

        lastRequestToDestination();
        assertThat(DESTINATION.takeRequest(200, TimeUnit.MILLISECONDS)).isNull();
        assertThat(attempts).hasValue(1);
    }

    @Test
    void exhausted_global_exchange_budget_returns_http_429_with_retry_after() {
        redis.opsForValue().set("gateway:teacher-git:exchange:{budget}:global", "100",
                Duration.ofMinutes(1)).block();
        client.post().uri(EXCHANGE).bodyValue("bootstrap").exchange()
                .expectStatus().isEqualTo(429).expectHeader().exists(HttpHeaders.RETRY_AFTER)
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON);
    }

    @Test
    void unavailable_exchange_budget_returns_http_503_with_retry_after() {
        doReturn(Mono.just(new RedisTeacherGitExchangeRateLimiter.Decision(
                RedisTeacherGitExchangeRateLimiter.Outcome.UNAVAILABLE, Duration.ofSeconds(5))))
                .when(exchangeLimiter).acquire(anyString());
        client.post().uri(EXCHANGE).bodyValue("bootstrap").exchange()
                .expectStatus().isEqualTo(503).expectHeader().valueEquals(HttpHeaders.RETRY_AFTER, "5")
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON);
    }

    @Test
    void exchange_and_authenticated_management_enforce_the_small_payload_limit() {
        doReturn(1024L).when(transportProperties).exchangeMaxRequestBytes();
        client.post().uri(EXCHANGE).bodyValue(new byte[2048]).exchange()
                .expectStatus().isEqualTo(413);
        UUID user = UUID.randomUUID();
        String sid = "management-size";
        seedSession(redis, user, sid);
        client.post().uri(MANAGEMENT).cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE,
                teacherToken(user, sid)).bodyValue(new byte[2048]).exchange()
                .expectStatus().isEqualTo(413);
    }

    @Test
    void authenticated_management_preserves_backend_500_and_has_a_total_deadline() {
        UUID user = UUID.randomUUID();
        String sid = "management-timeout";
        seedSession(redis, user, sid);
        String token = teacherToken(user, sid);
        destinationResponds(new MockResponse().setResponseCode(500).setBody("management failed"));
        client.get().uri(MANAGEMENT).cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, token)
                .exchange().expectStatus().isEqualTo(500)
                .expectBody(String.class).isEqualTo("management failed");
        doReturn(Duration.ofMillis(100)).when(transportProperties).exchangeTimeout();
        destinationResponds(new MockResponse().setBody("late").setHeadersDelay(500, TimeUnit.MILLISECONDS));
        client.get().uri(MANAGEMENT).cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, token)
                .exchange().expectStatus().isEqualTo(504);
    }

    @Test
    void student_assessment_transport_stays_private_and_unchanged() {
        client.get().uri("/api/practical-challenge/assessment/git/info/refs?service=git-upload-pack")
                .exchange().expectStatus().isUnauthorized();

        UUID attemptId = UUID.randomUUID();
        redis.opsForValue().set("assessment:" + attemptId, "1791547200").block();
        client.get().uri("/api/practical-challenge/assessment/git/info/refs?service=git-upload-pack")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TokenFactory.assessment(
                        UUID.randomUUID(), attemptId, "practical-challenge-service", "assessment.git"))
                .exchange().expectStatus().isOk();
    }
}
