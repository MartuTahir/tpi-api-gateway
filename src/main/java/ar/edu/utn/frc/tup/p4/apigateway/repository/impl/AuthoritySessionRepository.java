package ar.edu.utn.frc.tup.p4.apigateway.repository.impl;

import ar.edu.utn.frc.tup.p4.apigateway.repository.SessionRepository;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Repository;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatus;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;

/** Uncached admission against committed authority and exact SID state. */
@Repository("authoritySessionRepository")
public class AuthoritySessionRepository implements SessionRepository {
    /** Discovery-aware client; no credentials or user tokens are forwarded. */
    private final WebClient client;
    /** A bounded outage produces UNVERIFIABLE rather than an accepted cached SID. */
    private final Duration timeout;

    /**
     * @param webClient private Users protocol client
     * @param requestTimeout end-to-end admission budget
     */
    public AuthoritySessionRepository(@Qualifier("sessionAdmissionClient") WebClient webClient,
            @Value("${gateway.session-admission.timeout:PT2S}") Duration requestTimeout) {
        if (requestTimeout == null || requestTimeout.isZero() || requestTimeout.isNegative()) {
            throw new IllegalArgumentException("Session admission timeout must be positive");
        }
        this.client = webClient;
        this.timeout = requestTimeout;
    }

    /** {@inheritDoc} */
    @Override
    public Mono<SessionState> findSession(String userId, String sid) {
        return Mono.defer(() -> {
            UUID owner = UUID.fromString(userId);
            if (sid == null || !sid.matches("[A-Za-z0-9_-]{1,128}")) {
                return Mono.<SessionState>just(new SessionState.Absent());
            }
            return client.get().uri("/internal/session-admission/v1/{user}/{sid}", owner, sid)
                    .exchangeToMono(response -> {
                        if (response.statusCode().value() != HttpStatus.OK.value()) {
                            return response.releaseBody().then(Mono.error(
                                    new IllegalStateException("Unexpected session admission status")));
                        }
                        return response.<Map<String, Object>>bodyToMono(new ParameterizedTypeReference<>() { });
                    })
                    .switchIfEmpty(Mono.error(new IllegalStateException("Empty session admission response")))
                    .<SessionState>map(result -> {
                        if (!Integer.valueOf(1).equals(result.get("version"))
                                || !(result.get("active") instanceof Boolean)) {
                            throw new IllegalStateException("Unsupported session admission response");
                        }
                        return Boolean.TRUE.equals(result.get("active"))
                                ? new SessionState.Active(sid) : new SessionState.Absent();
                    });
        }).timeout(timeout).onErrorResume(error -> Mono.just(new SessionState.Unavailable(error)));
    }

}
