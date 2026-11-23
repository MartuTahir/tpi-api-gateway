package ar.edu.utn.frc.tup.p4.apigateway.filters;

import ar.edu.utn.frc.tup.p4.apigateway.security.CookieOrHeaderBearerConverter;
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
import reactor.test.StepVerifier;

import java.time.Clock;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Defence in depth: if a configuration bug let something private through
 * unauthenticated, this filter cuts it BEFORE IdentityPropagationFilter injects
 * empty headers the destination would trust blindly.
 */
class PrivateRouteGuardTest {

    private final PrivateRouteGuard guard = new PrivateRouteGuard(new ProblemWriter(Clock.systemUTC()));

    private Jwt.Builder jwt() {
        return Jwt.withTokenValue("x").header("alg", "RS256")
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(60))
                .subject("s");
    }

    private HttpStatus run(Jwt token) {
        return run(token, CookieOrHeaderBearerConverter.Channel.COOKIE);
    }

    private HttpStatus run(Jwt token, CookieOrHeaderBearerConverter.Channel channel) {
        var ex = MockServerWebExchange.from(MockServerHttpRequest.get("/api/users/me").build());
        // Decision 3 ("Sesion en Cookies"): checkShape() now requires type=user
        // to go by cookie. This test does not go through the real converter, so
        // the channel has to be marked by hand - otherwise EVERY person token,
        // no matter how well formed, would be rejected as "person-via-header"
        // and these tests would stop testing what they say.
        if (channel != null) {
            ex.getAttributes().put(CookieOrHeaderBearerConverter.ATTR_CHANNEL, channel);
        }
        Mono<Void> result = guard.filter(ex, e -> Mono.empty());
        if (token != null) {
            // Two-arg constructor: it is the ONLY one that leaves the token
            // authenticated, and it is what JwtReactiveAuthenticationManager
            // puts in the context in production. With the one-arg one the guard
            // rejects everything and the test would be checking the wrong thing.
            result = result.contextWrite(ReactiveSecurityContextHolder
                    .withAuthentication(new JwtAuthenticationToken(token, List.of())));
        }
        StepVerifier.create(result).verifyComplete();
        return (HttpStatus) ex.getResponse().getStatusCode();
    }

    @Test
    void no_Authentication_on_a_private_route_cuts_with_401() {
        assertThat(run(null)).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void an_unknown_type_cuts_with_401() {
        assertThat(run(jwt().claim("type", "robot").claim("roles", List.of("X")).build()))
                .isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void type_user_with_EMPTY_roles_cuts_with_401() {
        // If it happened, X-User-Roles would go out empty and the destination
        // would have a principal with no role: neither allowed nor denied.
        assertThat(run(jwt().claim("type", "user").claim("roles", List.of()).build()))
                .isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void type_service_WITHOUT_the_MS_role_cuts_with_401() {
        assertThat(run(jwt().claim("type", "service").claim("roles", List.of("STUDENT")).build()))
                .isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void a_well_formed_token_passes() {
        assertThat(run(jwt().claim("type", "user").claim("roles", List.of("STUDENT"))
                .claim("sid", "s").claim("est", "ACTIVE").claim("pwd", false)
                .claim("onb", false).build())).isNull();   // no status written: it continued the chain
    }

    @Test
    void an_ADMIN_role_gets_no_different_treatment_than_a_STUDENT_role() {
        // R3 - DoD criterion #11: it checks the SHAPE of the token, never the
        // role against the route. Both pass; the permission decision belongs to
        // the destination's @PreAuthorize, not here.
        Jwt admin = jwt().claim("type", "user").claim("roles", List.of("ADMIN"))
                .claim("sid", "s").claim("est", "ACTIVE").claim("pwd", false)
                .claim("onb", false).build();
        Jwt student = jwt().claim("type", "user").claim("roles", List.of("STUDENT"))
                .claim("sid", "s").claim("est", "ACTIVE").claim("pwd", false)
                .claim("onb", false).build();

        assertThat(run(admin)).isEqualTo(run(student)).isNull();
    }

    @Test
    void assessment_without_roles_via_header_passes() {
        Jwt token = assessmentJwt().build();
        assertThat(run(token, CookieOrHeaderBearerConverter.Channel.HEADER)).isNull();
    }

    @Test
    void assessment_via_cookie_is_rejected() {
        assertThat(run(assessmentJwt().build(), CookieOrHeaderBearerConverter.Channel.COOKIE))
                .isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void assessment_without_channel_is_rejected() {
        assertThat(run(assessmentJwt().build(), null)).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void agent_via_header_with_every_claim_passes() {
        assertThat(run(AgentJwts.valid("agent.read"), CookieOrHeaderBearerConverter.Channel.HEADER)).isNull();
    }

    @Test
    void agent_via_cookie_or_without_channel_is_rejected() {
        assertThat(run(AgentJwts.valid("agent.read"), CookieOrHeaderBearerConverter.Channel.COOKIE))
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(run(AgentJwts.valid("agent.read"), null)).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void agent_with_a_foreign_audience_without_organization_or_with_extra_roles_is_rejected() {
        for (Jwt broken : List.of(
                AgentJwts.custom("agent.read", b -> b.claim("aud", "users-service")),
                AgentJwts.custom("agent.read", b -> b.claims(c -> c.remove("aud"))),
                AgentJwts.custom("agent.read", b -> b.claims(c -> c.remove("org_id"))),
                AgentJwts.custom("agent.read", b -> b.claim("roles", List.of("PROFESSOR", "ADMIN"))),
                AgentJwts.custom("agent.read", b -> b.claim("scope", "agent.root")))) {
            assertThat(run(broken, CookieOrHeaderBearerConverter.Channel.HEADER))
                    .isEqualTo(HttpStatus.UNAUTHORIZED);
        }
    }

    private Jwt.Builder assessmentJwt() {
        return jwt().claim("type", "assessment")
                .claim("aid", "a3f1c2e4-77c1-4bd9-a11a-f1aaf1b2c3d4")
                .claim("scope", "assessment.git assessment.ai")
                .claim("aud", "practical-challenge-service")
                .claim("jti", "assessment-jti");
    }
}
