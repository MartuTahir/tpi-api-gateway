package ar.edu.utn.frc.tup.p4.apigateway.filters;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.AssessmentProperties;
import ar.edu.utn.frc.tup.p4.apigateway.repository.AssessmentRepository;
import ar.edu.utn.frc.tup.p4.apigateway.repository.AssessmentRepository.AssessmentState;
import ar.edu.utn.frc.tup.p4.apigateway.routing.PublicRouteMatcher;
import ar.edu.utn.frc.tup.p4.apigateway.security.AssessmentValidator;
import ar.edu.utn.frc.tup.p4.apigateway.security.CookieOrHeaderBearerConverter;
import ar.edu.utn.frc.tup.p4.apigateway.web.ProblemWriter;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import reactor.core.publisher.Mono;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AssessmentRevocationGuardTest {

    private static final String ATTEMPT_ID = "a3f1c2e4-77c1-4bd9-a11a-f1aaf1b2c3d4";

    private Jwt assessmentJwt() {
        Instant now = Instant.now();
        return Jwt.withTokenValue("token").header("alg", "RS256").subject("student-1")
                .issuedAt(now).expiresAt(now.plusSeconds(600)).claim("type", "assessment")
                .claim("aid", ATTEMPT_ID).claim("scope", "assessment.git")
                .claim("aud", "practical-challenge-service")
                .claim("jti", "assessment-jti").build();
    }

    private AssessmentRevocationGuard guard(AssessmentRepository repository, Duration timeout) {
        AssessmentValidator validator = new AssessmentValidator(repository,
                new AssessmentProperties(timeout, Duration.ofSeconds(5)));
        return new AssessmentRevocationGuard(validator, new PublicRouteMatcher(),
                new ProblemWriter(Clock.systemUTC()));
    }

    private MockServerWebExchange exchange(CookieOrHeaderBearerConverter.Channel channel) {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/practical-challenge/assessment/git").build());
        if (channel != null) {
            exchange.getAttributes().put(CookieOrHeaderBearerConverter.ATTR_CHANNEL, channel);
        }
        return exchange;
    }

    private Mono<Void> run(AssessmentRevocationGuard guard, MockServerWebExchange exchange,
                           AtomicInteger downstreamCalls) {
        return run(guard, exchange, assessmentJwt(), downstreamCalls);
    }

    private Mono<Void> run(AssessmentRevocationGuard guard, MockServerWebExchange exchange,
                           Jwt jwt, AtomicInteger downstreamCalls) {
        return guard.filter(exchange, current -> {
            downstreamCalls.incrementAndGet();
            return Mono.empty();
        }).contextWrite(ReactiveSecurityContextHolder.withAuthentication(
                new JwtAuthenticationToken(jwt, List.of())));
    }

    @Test
    void active_attempt_continues_and_the_guard_uses_order_five() {
        AssessmentRepository repository = attemptId ->
                Mono.just(new AssessmentState.Present());
        AssessmentRevocationGuard guard = guard(repository, Duration.ofSeconds(2));
        AtomicInteger downstreamCalls = new AtomicInteger();

        run(guard, exchange(CookieOrHeaderBearerConverter.Channel.HEADER), downstreamCalls).block();

        assertThat(downstreamCalls).hasValue(1);
        assertThat(guard.getOrder()).isEqualTo(5);
    }

    @Test
    void absent_key_is_401_and_does_not_invoke_the_chain() {
        AssessmentRepository repository = attemptId -> Mono.just(new AssessmentState.Absent());
        MockServerWebExchange exchange = exchange(CookieOrHeaderBearerConverter.Channel.HEADER);
        AtomicInteger downstreamCalls = new AtomicInteger();

        run(guard(repository, Duration.ofSeconds(2)), exchange, downstreamCalls).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(exchange.getResponse().getBodyAsString().block())
                .contains("/assessment-revoked")
                .contains("\"code\":\"GATEWAY_ASSESSMENT_REVOKED\"");
        assertThat(downstreamCalls).hasValue(0);
    }

    @Test
    void cookie_or_missing_channel_is_401_without_a_redis_read() {
        AssessmentRepository repository = mock(AssessmentRepository.class);
        MockServerWebExchange exchange = exchange(CookieOrHeaderBearerConverter.Channel.COOKIE);
        AtomicInteger downstreamCalls = new AtomicInteger();
        when(repository.findAttempt(ATTEMPT_ID)).thenReturn(Mono.just(new AssessmentState.Present()));

        run(guard(repository, Duration.ofSeconds(2)), exchange, downstreamCalls).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(exchange.getResponse().getBodyAsString().block())
                .contains("\"code\":\"UNAUTHENTICATED\"");
        assertThat(downstreamCalls).hasValue(0);
        verify(repository, never()).findAttempt(ATTEMPT_ID);
    }

    @Test
    void public_and_non_assessment_requests_bypass_assessment_revocation() {
        AssessmentRepository repository = mock(AssessmentRepository.class);
        AssessmentRevocationGuard guard = guard(repository, Duration.ofSeconds(2));
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/users/public/login").build());
        AtomicInteger downstreamCalls = new AtomicInteger();

        guard.filter(exchange, current -> {
            downstreamCalls.incrementAndGet();
            return Mono.empty();
        }).block();

        assertThat(downstreamCalls).hasValue(1);
        verify(repository, never()).findAttempt(ATTEMPT_ID);

        Jwt userToken = Jwt.withTokenValue("token").header("alg", "RS256")
                .subject("student-1").issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(60))
                .claim("type", "user").build();
        MockServerWebExchange privateExchange = exchange(CookieOrHeaderBearerConverter.Channel.COOKIE);
        AtomicInteger privateCalls = new AtomicInteger();
        run(guard, privateExchange, userToken, privateCalls).block();

        assertThat(privateCalls).hasValue(1);
        verify(repository, never()).findAttempt(ATTEMPT_ID);
    }

    @Test
    void unavailable_and_timed_out_reads_return_503_with_retry_after() {
        AssessmentRepository failing = attemptId -> Mono.just(
                new AssessmentState.Unavailable(new IllegalStateException("redis down")));
        MockServerWebExchange failedExchange = exchange(CookieOrHeaderBearerConverter.Channel.HEADER);
        run(guard(failing, Duration.ofSeconds(2)), failedExchange, new AtomicInteger()).block();

        assertThat(failedExchange.getResponse().getStatusCode())
                .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(failedExchange.getResponse().getHeaders().getFirst("Retry-After"))
                .isEqualTo("5");
        assertThat(failedExchange.getResponse().getBodyAsString().block())
                .contains("\"code\":\"SERVICE_UNAVAILABLE\"")
                .contains("\"retry_after_seconds\":5");

        AssessmentRepository hanging = attemptId -> Mono.never();
        MockServerWebExchange timeoutExchange = exchange(CookieOrHeaderBearerConverter.Channel.HEADER);
        run(guard(hanging, Duration.ofMillis(10)), timeoutExchange, new AtomicInteger())
                .block(Duration.ofSeconds(1));
        assertThat(timeoutExchange.getResponse().getStatusCode())
                .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    }
}
