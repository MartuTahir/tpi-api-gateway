package ar.edu.utn.frc.tup.p4.apigateway.web;

import ar.edu.utn.frc.tup.p4.apigateway.constants.GatewayErrorCode;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;

/**
 * Static adapter kept for callers that do not pass an error code yet. New code
 * uses {@link ProblemWriter}; both write the same body through one builder.
 *
 * <p>Removal condition: delete this class, and the deprecated
 * {@link #ATTR_EXTRAS} alias, as soon as no branch calls it. Its only users
 * are {@code OrganizationServiceGuard} and {@code InternalAuthzRouteGuard} on
 * the unmerged branches {@code feature/org-gateway-foundation},
 * {@code feature/integration-org-gateway} and
 * {@code feature/integration-m10-fixes}. Tracked in
 * https://github.com/2026-P4-BE/tpi-api-gateway/issues/65.
 */
// The adapter deduces the code from the type and status, mirrors an
// `account_status` extra as params.accountStatus, and reads the time from the UTC system
// clock because a static method has no injected Clock. Unmigrated guards on
// other branches still call it, so its signatures must not change.
@SuppressWarnings("PMD.CommentSize")
public final class ProblemDetails {

    /**
     * Exchange attribute where a filter leaves extra keys for the body.
     *
     * @deprecated moved to {@link ProblemWriter#ATTR_EXTRAS}; this alias keeps
     *     the guards on other branches compiling.
     */
    @Deprecated
    public static final String ATTR_EXTRAS = ProblemWriter.ATTR_EXTRAS;

    /** Root extra key the account gate uses (snake_case). */
    private static final String ACCOUNT_STATUS = "account_status";

    /** The same value as a params key (camelCase, as in users). */
    private static final String PARAM_ACCOUNT_STATUS = "accountStatus";

    /** Documented fallback clock of the static path. */
    private static final Clock SYSTEM_UTC = Clock.systemUTC();

    /**
     * Writes an RFC 9457 problem response (no {@code Retry-After}).
     * @param exchange current exchange; its response is written.
     * @param status HTTP status to return to the client.
     * @param type problem type URI identifying the error class.
     * @param title short human-readable title of the error class.
     * @param detail specific explanation for this occurrence.
     * @return Mono completing when the response is fully written.
     * @deprecated use {@link ProblemWriter#write} with an explicit
     *     {@link GatewayErrorCode}; this adapter only deduces the code.
     */
    @Deprecated
    public static Mono<Void> write(ServerWebExchange exchange, HttpStatus status,
                                      URI type, String title, String detail) {
        return adapt(exchange, status, type, title, detail, null);
    }

    /**
     * Writes an RFC 9457 problem response with a {@code Retry-After} header.
     * @param exchange current exchange; its response is written.
     * @param status HTTP status to return to the client.
     * @param type problem type URI identifying the error class.
     * @param title short human-readable title of the error class.
     * @param detail specific explanation for this occurrence.
     * @param retryAfter duration advertised in the {@code Retry-After} header.
     * @return Mono completing when the response is fully written.
     * @deprecated use {@link ProblemWriter#withRetryAfter} with an explicit
     *     {@link GatewayErrorCode}; this adapter only deduces the code.
     */
    @Deprecated
    public static Mono<Void> withRetryAfter(ServerWebExchange exchange, HttpStatus status,
                                           URI type, String title, String detail,
                                           Duration retryAfter) {
        return adapt(exchange, status, type, title, detail, retryAfter);
    }

    private static Mono<Void> adapt(ServerWebExchange exchange, HttpStatus status,
                                    URI type, String title, String detail,
                                    Duration retryAfter) {
        Map<String, Object> params = Map.of();
        Object extras = exchange.getAttribute(ProblemWriter.ATTR_EXTRAS);
        if (extras instanceof Map<?, ?> m && m.get(ACCOUNT_STATUS) != null) {
            params = Map.of(PARAM_ACCOUNT_STATUS, m.get(ACCOUNT_STATUS));
        }
        return ProblemWriter.render(exchange, SYSTEM_UTC, new ProblemWriter.Problem(status, type,
                GatewayErrorCode.fromType(type, status), title, detail, params, retryAfter));
    }

    private ProblemDetails() {
    }
}
