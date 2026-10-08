package ar.edu.utn.frc.tup.p4.apigateway.security;

import ar.edu.utn.frc.tup.p4.apigateway.repository.SessionRepository.SessionState;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import static org.assertj.core.api.Assertions.assertThat;

class SessionValidatorTest {

    @Test
    void validatesTheExactSessionCarriedByTheToken() {
        var validator = new SessionValidator((userId, sid) -> {
            assertThat(userId).isEqualTo("user-1");
            assertThat(sid).isEqualTo("sid-b");
            return Mono.just(new SessionState.Active(sid));
        });

        StepVerifier.create(validator.verify(person("sid-b")))
                .expectNext(SessionValidator.Decision.VALID)
                .verifyComplete();
    }

    @Test
    void aClosedSessionDoesNotInvalidateAnotherSessionOfTheSameUser() {
        var validator = new SessionValidator((userId, sid) -> Mono.just(
                "sid-b".equals(sid) ? new SessionState.Active(sid) : new SessionState.Absent()));

        StepVerifier.create(validator.verify(person("sid-a")))
                .expectNext(SessionValidator.Decision.CLOSED)
                .verifyComplete();
        StepVerifier.create(validator.verify(person("sid-b")))
                .expectNext(SessionValidator.Decision.VALID)
                .verifyComplete();
    }

    private Jwt person(String sid) {
        return Jwt.withTokenValue("token").header("alg", "RS256")
                .claim("type", "user")
                .claim("sub", "user-1")
                .claim("sid", sid)
                .build();
    }
}
