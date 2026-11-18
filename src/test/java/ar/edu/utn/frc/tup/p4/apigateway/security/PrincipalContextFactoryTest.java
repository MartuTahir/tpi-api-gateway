package ar.edu.utn.frc.tup.p4.apigateway.security;

import ar.edu.utn.frc.tup.p4.apigateway.constants.PrincipalType;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PrincipalContextFactoryTest {

    private Jwt.Builder base() {
        return Jwt.withTokenValue("x").header("alg", "RS256")
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(600))
                .claim("iss", "users-service");
    }

    @Test
    void a_person_token_is_mapped_in_full() {
        UUID sub = UUID.randomUUID();
        Jwt jwt = base().subject(sub.toString()).claim("type", "user")
                .claim("roles", List.of("STUDENT", "PROFESSOR")).claim("sid", "sid-1")
                .claim("est", "ACTIVE").claim("pwd", false).claim("onb", false).build();

        PrincipalContext p = PrincipalContext.from(jwt);

        assertThat(p.type()).isEqualTo(PrincipalType.USER);
        assertThat(p.subject()).isEqualTo(sub.toString());
        assertThat(p.roles()).containsExactly("STUDENT", "PROFESSOR");
        assertThat(p.sid()).isEqualTo("sid-1");
        assertThat(p.accountStatus()).isEqualTo("ACTIVE");
    }

    @Test
    void serializes_roles_with_a_comma_and_NO_space() {
        // DEC-05: on the destination's side, a single split(",") works.
        Jwt jwt = base().subject("s").claim("type", "user")
                .claim("roles", List.of("STUDENT", "PROFESSOR")).claim("sid", "s")
                .claim("est", "ACTIVE").claim("pwd", false).claim("onb", false).build();

        assertThat(PrincipalContext.from(jwt).rolesHeader()).isEqualTo("STUDENT,PROFESSOR");
    }

    @Test
    void service_header_puts_MS_FIRST_then_the_scopes() {
        // DEC-05: "MS + the token scope", in that order and stable.
        Jwt jwt = base().subject("cursos-service").claim("type", "service")
                .claim("roles", List.of("MS")).claim("aud", List.of("users-service"))
                .claim("scope", "users.profile.read").build();

        assertThat(PrincipalContext.from(jwt).scopesHeader()).isEqualTo("MS,users.profile.read");
    }

    @Test
    void emits_no_empty_values_no_trailing_comma_and_no_duplicates() {
        Jwt jwt = base().subject("cursos-service").claim("type", "service")
                .claim("roles", List.of("MS")).claim("aud", List.of("users-service"))
                .claim("scope", "users.profile.read  users.profile.read ").build();

        String header = PrincipalContext.from(jwt).scopesHeader();
        assertThat(header).isEqualTo("MS,users.profile.read");
        assertThat(header).doesNotEndWith(",").doesNotContain(",,").doesNotContain(", ");
    }

    @Test
    void an_unknown_type_is_rejected() {
        Jwt jwt = base().subject("s").claim("type", "robot").build();
        assertThatThrownBy(() -> PrincipalContext.from(jwt))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void a_service_token_carries_neither_sid_nor_est() {
        Jwt jwt = base().subject("cursos-service").claim("type", "service")
                .claim("roles", List.of("MS")).claim("aud", List.of("users-service"))
                .claim("scope", "users.profile.read").build();

        PrincipalContext p = PrincipalContext.from(jwt);
        assertThat(p.sid()).isNull();
        assertThat(p.accountStatus()).isNull();
    }

    @Test
    void a_boolean_claim_as_a_string_does_not_break_the_parsing() {
        // If users-service emits "true" (string) instead of true, the generic
        // getClaim throws ClassCastException and the gateway gives 500.
        Jwt jwt = base().subject("s").claim("type", "user")
                .claim("roles", List.of("STUDENT")).claim("sid", "s")
                .claim("est", "ACTIVE").claim("pwd", "true").claim("onb", "false").build();

        PrincipalContext p = PrincipalContext.from(jwt);
        assertThat(p.passwordChangeRequired()).isTrue();
        assertThat(p.onboardingPending()).isFalse();
    }

    @Test
    void a_boolean_claim_with_a_weird_type_gives_null_not_an_exception() {
        Jwt jwt = base().subject("s").claim("type", "user")
                .claim("roles", List.of("STUDENT")).claim("sid", "s")
                .claim("est", "ACTIVE").claim("pwd", List.of("si")).claim("onb", false).build();

        assertThat(PrincipalContext.booleanClaim(jwt, "pwd")).isNull();
        assertThat(PrincipalContext.booleanClaim(jwt, "ausente")).isNull();
    }

    @Test
    void matches_is_null_safe_and_case_sensitive() {
        assertThat(PrincipalType.USER.matches("user")).isTrue();
        assertThat(PrincipalType.USER.matches("User")).isFalse();
        assertThat(PrincipalType.USER.matches(null)).isFalse();
        assertThat(PrincipalType.SERVICE.matches("service")).isTrue();
    }

    @Test
    void assessment_context_has_attempt_identity_and_scope_only_headers() {
        String attemptId = UUID.randomUUID().toString();
        Jwt jwt = base().subject("student-1").claim("type", "assessment")
                .claim("aid", attemptId).claim("scope", "assessment.git assessment.ai assessment.git")
                .claim("roles", 42).claim("aud", List.of("practical-challenge-service"))
                .build();

        PrincipalContext principal = PrincipalContext.from(jwt);

        assertThat(principal.type()).isEqualTo(PrincipalType.ASSESSMENT);
        assertThat(principal.attemptId()).isEqualTo(attemptId);
        assertThat(principal.roles()).isEmpty();
        assertThat(principal.sid()).isNull();
        assertThat(principal.accountStatus()).isNull();
        assertThat(principal.onBehalfOf()).isNull();
        assertThat(principal.scopesHeader()).isEqualTo("assessment.git,assessment.ai");
        assertThat(principal.assessmentScopesHeader()).isEqualTo("assessment.git,assessment.ai");
    }

    @Test
    void an_agent_token_is_mapped_with_client_pat_scopes_and_account_state() {
        PrincipalContext p = PrincipalContext.from(
                ar.edu.utn.frc.tup.p4.apigateway.support.AgentJwts.valid("agent.read agent.draft"));

        assertThat(p.type()).isEqualTo(PrincipalType.AGENT);
        assertThat(p.subject()).isEqualTo(ar.edu.utn.frc.tup.p4.apigateway.support.AgentJwts.PROFESSOR_ID);
        assertThat(p.roles()).containsExactly("PROFESSOR");
        assertThat(p.scopes()).containsExactly("agent.read", "agent.draft");
        assertThat(p.clientId()).isEqualTo("claude-code");
        assertThat(p.patId()).isEqualTo(ar.edu.utn.frc.tup.p4.apigateway.support.AgentJwts.PAT_ID);
        assertThat(p.sid()).isNull();
        assertThat(p.accountStatus()).isEqualTo("ACTIVE");
        assertThat(p.agentScopesHeader()).isEqualTo("agent.read,agent.draft");
    }
}
