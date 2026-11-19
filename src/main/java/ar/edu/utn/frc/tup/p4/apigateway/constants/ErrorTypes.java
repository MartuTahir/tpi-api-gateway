package ar.edu.utn.frc.tup.p4.apigateway.constants;

import java.net.URI;

/**
 * The SAME types that users-service returns: one single namespace of error
 * types for the whole platform, so the frontend has one handling branch per
 * situation and does not care who answered.
 */
public final class ErrorTypes {

    /** Base URI of the platform error-type namespace. */
    private static final String BASE = "https://tpi.utn.frc/errors/";

    /** No token was presented, or it could not be authenticated. */
    public static final URI NOT_AUTHENTICATED = URI.create(BASE + "not-authenticated");

    /** The token is valid but does not have the required permission. */
    public static final URI ACCESS_DENIED = URI.create(BASE + "access-denied");

    /** The session was closed: logout, remote close or password change. */
    public static final URI SESSION_CLOSED = URI.create(BASE + "session-closed");

    /** The assessment attempt has no active revocation key. */
    public static final URI ASSESSMENT_REVOKED = URI.create(BASE + "assessment-revoked");

    /** The agent personal access token behind the JWT is no longer active. */
    public static final URI AGENT_REVOKED = URI.create(BASE + "agent-revoked");

    /** The agent JWT is past its expiry: the client must exchange its token again. */
    public static final URI AGENT_TOKEN_EXPIRED = URI.create(BASE + "agent-token-expired");

    /** The aud claim does not match the destination service. */
    public static final URI INVALID_AUDIENCE = URI.create(BASE + "invalid-audience");

    /** The account is not ACTIVE yet. */
    public static final URI PENDING_ACCOUNT = URI.create(BASE + "pending-account");

    /** The account must change its password before continuing. */
    public static final URI PASSWORD_CHANGE_REQUIRED = URI.create(BASE + "password-change-required");

    /** The account still has onboarding gates pending. */
    public static final URI ONBOARDING_PENDING = URI.create(BASE + "onboarding-pending");

    /** Redis or a downstream service is not responding. */
    public static final URI SERVICE_UNAVAILABLE = URI.create(BASE + "service-unavailable");

    /** A special streaming lane has no free transfer permits. */
    public static final URI SERVICE_OVERLOADED = URI.create(BASE + "service-overloaded");

    /** A configured special-route upstream could not be reached by the gateway. */
    public static final URI GATEWAY_UPSTREAM_UNAVAILABLE = URI.create(BASE + "gateway-upstream-unavailable");

    /** No route matches the requested path. */
    public static final URI ROUTE_NOT_FOUND = URI.create(BASE + "route-not-found");

    /** The route exists, but not for this HTTP method. */
    public static final URI METHOD_NOT_ALLOWED = URI.create(BASE + "method-not-allowed");
    /**
     * Umbrella for any other ResponseStatusException that reaches the general
     * handler (400, 409, 415, ...). Fixed, sanitized messages: the exception's
     * message is never copied to the body.
     */
    public static final URI UNEXPECTED_ERROR = URI.create(BASE + "unexpected-error");
    /** DEC-24: the SAME one auth/ uses for its per-email limit. */
    public static final URI TOO_MANY_ATTEMPTS = URI.create(BASE + "too-many-attempts");

    /** A query organization differs from the signed organization context. */
    public static final URI ORGANIZATION_MISMATCH = URI.create(BASE + "organization-mismatch");

    /** A service tenant route requires a signed organization context. */
    public static final URI ORGANIZATION_REQUIRED = URI.create(BASE + "organization-required");

    private ErrorTypes() {
    }
}
