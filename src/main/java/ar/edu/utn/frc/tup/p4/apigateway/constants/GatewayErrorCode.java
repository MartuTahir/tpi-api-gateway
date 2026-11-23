package ar.edu.utn.frc.tup.p4.apigateway.constants;

import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;

import java.net.URI;
import java.util.List;

/**
 * Stable value sent in the {@code code} member of every gateway error body.
 * The frontend picks its text from this value, never from the detail. The
 * constant name is the wire value: never rename or reuse a code. Codes shared
 * with users-service keep its exact names; the rest carry a GATEWAY_ prefix.
 */
// The type URI is kept as well: other services key on it, so it never
// changes. See docs/ERROR-CODES.md for the catalog and known divergences.
// Javadoc kept whole: fromType documents the split the adapters rely on.
@SuppressWarnings("PMD.CommentSize")
public enum GatewayErrorCode {

    /** No token, or a token that could not be authenticated. */
    UNAUTHENTICATED(ErrorTypes.NOT_AUTHENTICATED, HttpStatus.UNAUTHORIZED),

    /** Authenticated, but without access to the resource. */
    FORBIDDEN(ErrorTypes.ACCESS_DENIED, HttpStatus.FORBIDDEN),

    /** No route matches the requested path. */
    ROUTE_NOT_FOUND(ErrorTypes.ROUTE_NOT_FOUND, HttpStatus.NOT_FOUND),

    /** The route exists, but not for this HTTP method. */
    METHOD_NOT_ALLOWED(ErrorTypes.METHOD_NOT_ALLOWED, HttpStatus.METHOD_NOT_ALLOWED),

    /** Redis or a downstream service is not responding. */
    SERVICE_UNAVAILABLE(ErrorTypes.SERVICE_UNAVAILABLE, HttpStatus.SERVICE_UNAVAILABLE),

    /** Unexpected failure; no internal detail is exposed. */
    INTERNAL_ERROR(ErrorTypes.UNEXPECTED_ERROR, HttpStatus.INTERNAL_SERVER_ERROR),

    /** The session was closed: logout, remote close or password change. */
    USERS_SESSION_CLOSED(ErrorTypes.SESSION_CLOSED, HttpStatus.UNAUTHORIZED),

    /** The account is not ACTIVE yet. */
    USERS_PENDING_ACCOUNT(ErrorTypes.PENDING_ACCOUNT, HttpStatus.FORBIDDEN),

    /** The account must change its password before continuing. */
    USERS_PASSWORD_CHANGE_REQUIRED(ErrorTypes.PASSWORD_CHANGE_REQUIRED, HttpStatus.FORBIDDEN),

    /** The account still has onboarding gates pending. */
    USERS_ONBOARDING_PENDING(ErrorTypes.ONBOARDING_PENDING, HttpStatus.FORBIDDEN),

    /** The per-route rate limit was exceeded. */
    GATEWAY_RATE_LIMITED(ErrorTypes.TOO_MANY_ATTEMPTS, HttpStatus.TOO_MANY_REQUESTS),

    /** A special streaming lane has no free transfer permits. */
    GATEWAY_SERVICE_OVERLOADED(ErrorTypes.SERVICE_OVERLOADED, HttpStatus.SERVICE_UNAVAILABLE),

    /** A special-route upstream could not be reached. */
    GATEWAY_UPSTREAM_UNAVAILABLE(ErrorTypes.GATEWAY_UPSTREAM_UNAVAILABLE,
            HttpStatus.SERVICE_UNAVAILABLE),

    /** The assessment attempt has no active revocation key. */
    GATEWAY_ASSESSMENT_REVOKED(ErrorTypes.ASSESSMENT_REVOKED, HttpStatus.UNAUTHORIZED),

    /** The agent personal access token has no active revocation key. */
    GATEWAY_AGENT_REVOKED(ErrorTypes.AGENT_REVOKED, HttpStatus.UNAUTHORIZED),

    /** The agent JWT is past its expiry. */
    GATEWAY_AGENT_TOKEN_EXPIRED(ErrorTypes.AGENT_TOKEN_EXPIRED, HttpStatus.UNAUTHORIZED),

    /** The aud claim does not match the destination service. */
    GATEWAY_INVALID_AUDIENCE(ErrorTypes.INVALID_AUDIENCE, HttpStatus.FORBIDDEN),

    /** A query organization differs from the signed organization context. */
    GATEWAY_ORGANIZATION_MISMATCH(ErrorTypes.ORGANIZATION_MISMATCH, HttpStatus.FORBIDDEN),

    /** A service tenant route requires a signed organization context. */
    GATEWAY_ORGANIZATION_REQUIRED(ErrorTypes.ORGANIZATION_REQUIRED, HttpStatus.FORBIDDEN),

    /** Any other 4xx; it is sent with the actual status of the rejection. */
    GATEWAY_REQUEST_REJECTED(ErrorTypes.UNEXPECTED_ERROR, HttpStatus.BAD_REQUEST);

    /** Codes that own their default status on every service, for fromStatus. */
    private static final List<GatewayErrorCode> STATUS_MAPPED = List.of(
            UNAUTHENTICATED, FORBIDDEN, ROUTE_NOT_FOUND, METHOD_NOT_ALLOWED, SERVICE_UNAVAILABLE);

    /** Problem type URI sent in the {@code type} member; never changes. */
    private final URI typeUri;

    /** Default HTTP status for this code. */
    private final HttpStatus defaultStatus;

    GatewayErrorCode(URI problemType, HttpStatus httpStatus) {
        this.typeUri = problemType;
        this.defaultStatus = httpStatus;
    }

    /**
     * Returns the problem type URI this code is sent with.
     *
     * @return the problem type URI
     */
    public URI type() {
        return typeUri;
    }

    /**
     * Returns the default HTTP status of this code.
     *
     * @return the default HTTP status
     */
    public HttpStatus status() {
        return defaultStatus;
    }

    /**
     * Deduces the code of a rejection that only knows its type and status.
     * A known type (other than unexpected-error) gives its own code; the
     * unexpected-error type and any unknown type fall back to
     * {@link #fromStatus(HttpStatusCode)}.
     *
     * @param problemType the problem type URI of the rejection
     * @param httpStatus  the HTTP status of the rejection
     * @return the matching code
     */
    public static GatewayErrorCode fromType(URI problemType, HttpStatusCode httpStatus) {
        if (!ErrorTypes.UNEXPECTED_ERROR.equals(problemType)) {
            for (GatewayErrorCode code : values()) {
                if (code.typeUri.equals(problemType)) {
                    return code;
                }
            }
        }
        return fromStatus(httpStatus);
    }

    /**
     * Deduces the shared code of a rejection from its status alone: 401, 403,
     * 404, 405 and 503 give their shared codes, any other 5xx is
     * {@link #INTERNAL_ERROR}, and any other 4xx is
     * {@link #GATEWAY_REQUEST_REJECTED}. A status that is not an error (1xx,
     * 2xx, 3xx) is {@link #INTERNAL_ERROR}: a rejection is never a success or
     * a redirect.
     *
     * @param httpStatus the HTTP status of the rejection
     * @return the matching code
     */
    public static GatewayErrorCode fromStatus(HttpStatusCode httpStatus) {
        for (GatewayErrorCode code : STATUS_MAPPED) {
            if (httpStatus.isSameCodeAs(code.defaultStatus)) {
                return code;
            }
        }
        return httpStatus.is4xxClientError() ? GATEWAY_REQUEST_REJECTED : INTERNAL_ERROR;
    }
}
