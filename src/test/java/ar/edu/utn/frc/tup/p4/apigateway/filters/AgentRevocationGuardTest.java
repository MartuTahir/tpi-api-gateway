package ar.edu.utn.frc.tup.p4.apigateway.filters;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.AgentProperties;
import ar.edu.utn.frc.tup.p4.apigateway.repository.AgentRepository;
import ar.edu.utn.frc.tup.p4.apigateway.repository.AgentRepository.AgentState;
import ar.edu.utn.frc.tup.p4.apigateway.routing.PublicRouteMatcher;
import ar.edu.utn.frc.tup.p4.apigateway.security.AgentValidator;
import ar.edu.utn.frc.tup.p4.apigateway.security.CookieOrHeaderBearerConverter;
import ar.edu.utn.frc.tup.p4.apigateway.security.CookieOrHeaderBearerConverter.Channel;
import ar.edu.utn.frc.tup.p4.apigateway.support.AgentJwts;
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
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AgentRevocationGuardTest {

    private AgentRevocationGuard guard(AgentRepository repository, Duration timeout) {
        AgentValidator validator = new AgentValidator(repository,
                new AgentProperties(timeout, Duration.ofSeconds(5), List.of()));
        return new AgentRevocationGuard(validator, new PublicRouteMatcher(), new ProblemWriter(Clock.systemUTC()));
    }

    private MockServerWebExchange exchange(String path, Channel channel) {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get(path).build());
        if (channel != null) {
            exchange.getAttributes().put(CookieOrHeaderBearerConverter.ATTR_CHANNEL, channel);
        }
        return exchange;
    }

    private MockServerWebExchange privateExchange(Channel channel) {
        return exchange("/api/course/course-cohorts", channel);
    }

    private Mono<Void> run(AgentRevocationGuard guard, MockServerWebExchange exchange, Jwt jwt,
                           AtomicInteger calls) {
        return guard.filter(exchange, current -> {
            calls.incrementAndGet();
            return Mono.empty();
        }).contextWrite(ReactiveSecurityContextHolder.withAuthentication(new JwtAuthenticationToken(jwt, List.of())));
    }

    @Test
    void an_active_token_continues_and_the_guard_runs_at_order_five() {
        AgentRevocationGuard guard = guard(id -> Mono.just(new AgentState.Present()), Duration.ofSeconds(2));
        AtomicInteger calls = new AtomicInteger();

        run(guard, privateExchange(Channel.HEADER), AgentJwts.valid("agent.read"), calls).block();

        assertThat(calls).hasValue(1);
        assertThat(guard.getOrder()).isEqualTo(5);
    }

    @Test
    void a_revoked_token_with_a_live_jwt_is_401_agent_revoked_and_never_reaches_the_chain() {
        MockServerWebExchange exchange = privateExchange(Channel.HEADER);
        AtomicInteger calls = new AtomicInteger();

        run(guard(id -> Mono.just(new AgentState.Absent()), Duration.ofSeconds(2)), exchange,
                AgentJwts.valid("agent.read"), calls).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(exchange.getResponse().getBodyAsString().block())
                .contains("/agent-revoked").contains("\"code\":\"GATEWAY_AGENT_REVOKED\"");
        assertThat(calls).hasValue(0);
    }

    @Test
    void an_absent_key_on_a_jwt_past_its_exp_is_401_agent_token_expired() {
        MockServerWebExchange exchange = privateExchange(Channel.HEADER);
        AtomicInteger calls = new AtomicInteger();
        Jwt expired = AgentJwts.custom("agent.read", b -> b.issuedAt(Instant.now().minusSeconds(630))
                .expiresAt(Instant.now().minusSeconds(30)));

        run(guard(id -> Mono.just(new AgentState.Absent()), Duration.ofSeconds(2)), exchange, expired, calls)
                .block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(exchange.getResponse().getBodyAsString().block())
                .contains("/agent-token-expired").contains("\"code\":\"GATEWAY_AGENT_TOKEN_EXPIRED\"");
        assertThat(calls).hasValue(0);
    }

    @Test
    void the_redis_key_read_is_agent_colon_pat_id_taken_from_the_signed_claim() {
        AgentRepository repository = mock(AgentRepository.class);
        when(repository.findToken(anyString())).thenReturn(Mono.just(new AgentState.Present()));

        run(guard(repository, Duration.ofSeconds(2)), privateExchange(Channel.HEADER),
                AgentJwts.valid("agent.read"), new AtomicInteger()).block();

        verify(repository).findToken(AgentJwts.PAT_ID);
    }

    @Test
    void redis_failure_is_503_with_retry_after_and_fails_closed() {
        MockServerWebExchange exchange = privateExchange(Channel.HEADER);
        AtomicInteger calls = new AtomicInteger();

        run(guard(id -> Mono.just(new AgentState.Unavailable(new IllegalStateException("redis down"))),
                Duration.ofSeconds(2)), exchange, AgentJwts.valid("agent.read"), calls).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(exchange.getResponse().getHeaders().getFirst("Retry-After")).isEqualTo("5");
        assertThat(exchange.getResponse().getBodyAsString().block())
                .contains("\"code\":\"SERVICE_UNAVAILABLE\"").contains("\"retryAfterSeconds\":5");
        assertThat(calls).hasValue(0);
    }

    @Test
    void a_redis_read_timeout_is_503_and_fails_closed() {
        MockServerWebExchange exchange = privateExchange(Channel.HEADER);
        AtomicInteger calls = new AtomicInteger();

        run(guard(id -> Mono.never(), Duration.ofMillis(10)), exchange, AgentJwts.valid("agent.read"), calls)
                .block(Duration.ofSeconds(1));

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(calls).hasValue(0);
    }

    @Test
    void the_cookie_channel_is_401_without_any_redis_read() {
        AgentRepository repository = mock(AgentRepository.class);
        MockServerWebExchange exchange = privateExchange(Channel.COOKIE);
        AtomicInteger calls = new AtomicInteger();

        run(guard(repository, Duration.ofSeconds(2)), exchange, AgentJwts.valid("agent.read"), calls).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(exchange.getResponse().getBodyAsString().block()).contains("\"code\":\"UNAUTHENTICATED\"");
        assertThat(calls).hasValue(0);
        verify(repository, never()).findToken(anyString());
    }

    @Test
    void a_token_with_a_foreign_audience_or_without_organization_is_401_without_a_redis_read() {
        AgentRepository repository = mock(AgentRepository.class);
        for (Jwt broken : List.of(
                AgentJwts.custom("agent.read", b -> b.claim("aud", "course-service")),
                AgentJwts.custom("agent.read", b -> b.claims(c -> c.remove("org_id"))))) {
            MockServerWebExchange exchange = privateExchange(Channel.HEADER);
            AtomicInteger calls = new AtomicInteger();

            run(guard(repository, Duration.ofSeconds(2)), exchange, broken, calls).block();

            assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
            assertThat(calls).hasValue(0);
        }
        verify(repository, never()).findToken(anyString());
    }

    @Test
    void public_routes_and_other_principals_bypass_the_agent_guard() {
        AgentRepository repository = mock(AgentRepository.class);
        AgentRevocationGuard guard = guard(repository, Duration.ofSeconds(2));

        AtomicInteger publicCalls = new AtomicInteger();
        run(guard, exchange("/api/users/public/auth/agent-tokens/exchange", Channel.HEADER),
                AgentJwts.valid("agent.read"), publicCalls).block();
        assertThat(publicCalls).hasValue(1);

        Jwt user = Jwt.withTokenValue("token").header("alg", "RS256").subject("p-1")
                .claim("type", "user").build();
        AtomicInteger userCalls = new AtomicInteger();
        run(guard, privateExchange(Channel.COOKIE), user, userCalls).block();
        assertThat(userCalls).hasValue(1);

        verify(repository, never()).findToken(anyString());
    }
}
