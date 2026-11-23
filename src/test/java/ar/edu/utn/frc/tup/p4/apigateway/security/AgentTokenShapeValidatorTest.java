package ar.edu.utn.frc.tup.p4.apigateway.security;

import ar.edu.utn.frc.tup.p4.apigateway.security.CookieOrHeaderBearerConverter.Channel;
import ar.edu.utn.frc.tup.p4.apigateway.support.AgentJwts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.security.oauth2.jwt.Jwt;

import java.time.Instant;
import java.util.List;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;

class AgentTokenShapeValidatorTest {

    private static AgentTokenShapeValidator.Result check(Consumer<Jwt.Builder> breaker) {
        return AgentTokenShapeValidator.validate(AgentJwts.custom("agent.read agent.draft", breaker),
                Channel.HEADER);
    }

    @Test
    void a_complete_agent_token_via_header_is_valid_and_exposes_its_claims() {
        var result = AgentTokenShapeValidator.validate(AgentJwts.valid("agent.read agent.draft"), Channel.HEADER);

        assertThat(result.valid()).isTrue();
        assertThat(result.claims().patId()).isEqualTo(AgentJwts.PAT_ID);
        assertThat(result.claims().organizationId()).isEqualTo(AgentJwts.ORG_ID);
        assertThat(result.claims().clientId()).isEqualTo("claude-code");
        assertThat(result.claims().scopes()).containsExactly("agent.read", "agent.draft");
    }

    @ParameterizedTest
    @ValueSource(strings = {"COOKIE"})
    void the_cookie_channel_is_rejected(String channel) {
        var result = AgentTokenShapeValidator.validate(AgentJwts.valid("agent.read"), Channel.valueOf(channel));
        assertThat(result.reason()).isEqualTo("agent-via-cookie");
    }

    @Test
    void a_missing_channel_is_rejected_like_a_cookie() {
        assertThat(AgentTokenShapeValidator.validate(AgentJwts.valid("agent.read"), null).reason())
                .isEqualTo("agent-via-cookie");
    }

    @Test
    void another_type_is_not_an_agent_token() {
        assertThat(check(b -> b.claim("type", "user")).reason()).isEqualTo("claim-invalid-type");
    }

    @Test
    void the_audience_must_be_exactly_the_gateway_string() {
        assertThat(check(b -> b.claim("aud", "course-service")).reason()).isEqualTo("claim-invalid-aud");
        assertThat(check(b -> b.claim("aud", List.of("api-gateway"))).reason()).isEqualTo("claim-invalid-aud");
        assertThat(check(b -> b.claim("aud", List.of("api-gateway", "course-service"))).reason())
                .isEqualTo("claim-invalid-aud");
        assertThat(check(b -> b.claims(c -> c.remove("aud"))).reason()).isEqualTo("claim-invalid-aud");
        assertThat(check(b -> b.claim("aud", "API-GATEWAY")).reason()).isEqualTo("claim-invalid-aud");
    }

    @Test
    void the_organization_is_mandatory_and_must_be_a_uuid() {
        assertThat(check(b -> b.claims(c -> c.remove("org_id"))).reason()).isEqualTo("claim-invalid-org");
        assertThat(check(b -> b.claim("org_id", "")).reason()).isEqualTo("claim-invalid-org");
        assertThat(check(b -> b.claim("org_id", "tup")).reason()).isEqualTo("claim-invalid-org");
        assertThat(check(b -> b.claim("org_id", 7)).reason()).isEqualTo("claim-invalid-org");
    }

    @Test
    void the_subject_is_mandatory() {
        assertThat(check(b -> b.subject(" ")).reason()).isEqualTo("claim-missing-sub");
    }

    @Test
    void pat_id_must_be_a_canonical_uuid() {
        assertThat(check(b -> b.claims(c -> c.remove("pat_id"))).reason()).isEqualTo("claim-invalid-pat-id");
        assertThat(check(b -> b.claim("pat_id", "42")).reason()).isEqualTo("claim-invalid-pat-id");
        assertThat(check(b -> b.claim("pat_id", AgentJwts.PAT_ID.toUpperCase())).reason())
                .isEqualTo("claim-invalid-pat-id");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "Claude-Code", "-x", "has space", "a/b"})
    void client_id_must_match_the_closed_shape(String clientId) {
        assertThat(check(b -> b.claim("client_id", clientId)).reason())
                .isEqualTo("claim-missing-client-id");
    }

    @Test
    void a_missing_client_id_is_rejected() {
        assertThat(check(b -> b.claims(c -> c.remove("client_id"))).reason())
                .isEqualTo("claim-missing-client-id");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "agent.read agent.admin", "assessment.git", "read", "agent.read,agent.nope"})
    void scopes_must_be_non_empty_and_inside_the_closed_catalogue(String scope) {
        assertThat(check(b -> b.claim("scope", scope)).reason()).isEqualTo("claim-invalid-scope");
    }

    @ParameterizedTest
    @ValueSource(strings = {"agent.roster.read", "agent.read agent.roster.read", "agent.read,agent.roster.read"})
    void the_roster_scope_is_part_of_the_closed_catalogue(String scope) {
        assertThat(check(b -> b.claim("scope", scope)).valid()).isTrue();
    }

    @Test
    void roles_must_be_exactly_professor() {
        assertThat(check(b -> b.claim("roles", List.of("ADMIN"))).reason()).isEqualTo("claim-invalid-roles");
        assertThat(check(b -> b.claim("roles", List.of("PROFESSOR", "ADMIN"))).reason())
                .isEqualTo("claim-invalid-roles");
        assertThat(check(b -> b.claim("roles", List.of())).reason()).isEqualTo("claim-invalid-roles");
        assertThat(check(b -> b.claims(c -> c.remove("roles"))).reason()).isEqualTo("claim-invalid-roles");
    }

    @Test
    void jti_and_issue_time_are_mandatory() {
        assertThat(check(b -> b.claims(c -> c.remove("jti"))).reason()).isEqualTo("claim-missing-jti");
        assertThat(check(b -> b.claims(c -> c.remove("iat"))).reason()).isEqualTo("claim-invalid-iat");
    }

    @Test
    void the_lifetime_must_be_positive_and_at_most_fifteen_minutes() {
        Instant now = Instant.now();
        assertThat(check(b -> b.issuedAt(now).expiresAt(now.plusSeconds(900))).valid()).isTrue();
        assertThat(check(b -> b.issuedAt(now).expiresAt(now.plusSeconds(901))).reason())
                .isEqualTo("claim-invalid-exp");
        assertThat(check(b -> b.issuedAt(now).expiresAt(now.plusSeconds(1))).valid()).isTrue();
        assertThat(check(b -> b.claims(c -> c.remove("exp"))).reason()).isEqualTo("claim-invalid-exp");
    }

    @Test
    void account_state_claims_are_mandatory() {
        assertThat(check(b -> b.claims(c -> c.remove("est"))).reason()).isEqualTo("claim-missing-account-state");
        assertThat(check(b -> b.claims(c -> c.remove("pwd"))).reason()).isEqualTo("claim-missing-account-state");
        assertThat(check(b -> b.claims(c -> c.remove("onb"))).reason()).isEqualTo("claim-missing-account-state");
    }
}
