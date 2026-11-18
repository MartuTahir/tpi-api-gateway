package ar.edu.utn.frc.tup.p4.apigateway.support;

import org.springframework.security.oauth2.jwt.Jwt;

import java.time.Instant;
import java.util.List;
import java.util.function.Consumer;

/** Builds decoded agent JWTs for unit tests; every call starts from a fully valid token. */
public final class AgentJwts {

    public static final String ORG_ID = "33333333-3333-4333-8333-333333333333";
    public static final String PAT_ID = "a3f1c2e4-77c1-4bd9-a11a-f1aaf1b2c3d4";
    public static final String PROFESSOR_ID = "5d2f6a1e-0c4b-4f3a-9d7e-2b1c8a9e7f10";

    /** @return a valid agent token carrying the given scopes */
    public static Jwt valid(String scope) {
        return custom(scope, b -> { });
    }

    /** @return a valid agent token that the customizer may break */
    public static Jwt custom(String scope, Consumer<Jwt.Builder> customizer) {
        Instant now = Instant.now();
        Jwt.Builder builder = Jwt.withTokenValue("token").header("alg", "RS256")
                .subject(PROFESSOR_ID).issuedAt(now).expiresAt(now.plusSeconds(600))
                .claim("type", "agent").claim("aud", "api-gateway").claim("org_id", ORG_ID)
                .claim("pat_id", PAT_ID).claim("client_id", "claude-code").claim("scope", scope)
                .claim("roles", List.of("PROFESSOR")).claim("est", "ACTIVE").claim("pwd", false)
                .claim("onb", false).claim("jti", "agent-jti");
        customizer.accept(builder);
        return builder.build();
    }

    private AgentJwts() {
    }
}
