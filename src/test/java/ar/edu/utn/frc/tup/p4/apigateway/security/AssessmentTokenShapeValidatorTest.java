package ar.edu.utn.frc.tup.p4.apigateway.security;

import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import static ar.edu.utn.frc.tup.p4.apigateway.security.CookieOrHeaderBearerConverter.Channel;
import static org.assertj.core.api.Assertions.assertThat;

class AssessmentTokenShapeValidatorTest {

    private static final String ATTEMPT_ID = "a3f1c2e4-77c1-4bd9-a11a-f1aaf1b2c3d4";

    private Jwt validToken(Consumer<Jwt.Builder> customizer) {
        Instant now = Instant.parse("2026-10-09T12:00:00Z");
        Jwt.Builder builder = Jwt.withTokenValue("token").header("alg", "RS256")
                .subject("student-1").issuedAt(now).expiresAt(now.plusSeconds(600))
                .claim("type", "assessment").claim("aid", ATTEMPT_ID)
                .claim("scope", "assessment.git assessment.ai assessment.git")
                .claim("aud", "practical-challenge-service")
                .claim("jti", "assessment-jti");
        customizer.accept(builder);
        return builder.build();
    }

    @Test
    void minimal_assessment_without_roles_is_valid_on_the_header_channel() {
        var result = AssessmentTokenShapeValidator.validate(validToken(builder -> { }), Channel.HEADER);

        assertThat(result.valid()).isTrue();
        assertThat(result.claims().attemptId()).isEqualTo(ATTEMPT_ID);
        assertThat(result.claims().scopes()).containsExactly("assessment.git", "assessment.ai");
        assertThat(result.claims().audience()).isEqualTo("practical-challenge-service");
    }

    @Test
    void roles_are_ignored_even_when_the_claim_has_an_unexpected_type() {
        var result = AssessmentTokenShapeValidator.validate(
                validToken(builder -> builder.claim("roles", 42)), Channel.HEADER);

        assertThat(result.valid()).isTrue();
    }

    @Test
    void cookie_and_missing_channel_are_rejected() {
        Jwt token = validToken(builder -> { });

        assertThat(AssessmentTokenShapeValidator.validate(token, Channel.COOKIE).reason())
                .isEqualTo("assessment-via-cookie");
        assertThat(AssessmentTokenShapeValidator.validate(token, null).valid()).isFalse();
    }

    @Test
    void missing_or_malformed_required_claims_are_rejected_without_throwing() {
        List<Consumer<Jwt.Builder>> invalidClaims = List.of(
                builder -> builder.subject(" "),
                builder -> builder.claim("aid", null),
                builder -> builder.claim("aid", 12),
                builder -> builder.claim("aid", ATTEMPT_ID.toUpperCase()),
                builder -> builder.claim("aid", "not-a-uuid"),
                builder -> builder.claim("scope", null),
                builder -> builder.claim("scope", "assessment.unknown"),
                builder -> builder.claim("jti", null),
                builder -> builder.claim("aud", null),
                builder -> builder.claim("aud", List.of("users-service")),
                builder -> builder.claim("aud", List.of("users-service", "cursos-service")),
                builder -> builder.claim("iat", null),
                builder -> builder.claim("exp", null));

        for (Consumer<Jwt.Builder> invalid : invalidClaims) {
            assertThat(AssessmentTokenShapeValidator.validate(validToken(invalid), Channel.HEADER).valid())
                    .isFalse();
        }
    }

    @Test
    void scope_values_must_belong_to_the_assessment_catalog() {
        var result = AssessmentTokenShapeValidator.validate(
                validToken(builder -> builder.claim("scope", "assessment.git users.profile.read")),
                Channel.HEADER);

        assertThat(result.valid()).isFalse();
        assertThat(result.reason()).isEqualTo("claim-invalid-scope");
    }

    @Test
    void type_and_subject_are_required() {
        assertThat(AssessmentTokenShapeValidator.validate(
                validToken(builder -> builder.claim("type", "service")), Channel.HEADER).valid())
                .isFalse();
        assertThat(AssessmentTokenShapeValidator.validate(
                validToken(builder -> builder.subject(null)), Channel.HEADER).valid()).isFalse();
    }

    @Test
    void lowercase_uuid_round_trip_is_required() {
        String uppercase = UUID.fromString(ATTEMPT_ID).toString().toUpperCase();
        var result = AssessmentTokenShapeValidator.validate(
                validToken(builder -> builder.claim("aid", uppercase)), Channel.HEADER);

        assertThat(result.reason()).isEqualTo("claim-invalid-aid");
    }
}
