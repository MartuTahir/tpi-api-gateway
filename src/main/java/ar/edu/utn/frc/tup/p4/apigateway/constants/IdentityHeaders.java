package ar.edu.utn.frc.tup.p4.apigateway.constants;

import java.util.List;

/** The contract from section 06 of the gateway manifesto. Do not invent new names. */
public final class IdentityHeaders {

    /** Header carrying the principal type (user or service). */
    public static final String PRINCIPAL_TYPE = "X-Principal-Type";
    /** Header carrying the user id. */
    public static final String USER_ID = "X-User-Id";
    /** Header carrying the user roles. */
    public static final String USER_ROLES = "X-User-Roles";
    /** Header carrying the validated user session id. */
    public static final String SESSION_ID = "X-Session-Id";
    /** Header carrying the service id. */
    public static final String SERVICE_ID = "X-Service-Id";
    /** Header carrying the service scopes. */
    public static final String SERVICE_SCOPES = "X-Service-Scopes";
    /** Header carrying the request id. */
    public static final String REQUEST_ID = "X-Request-Id";

    /**
     * The five that the Gateway ALWAYS strips before injecting. Anti-spoofing.
     * traceparent is NOT here: the incoming one is accepted (W3C Trace
     * Context), because overwriting it splits the trace in two right at the
     * edge.
     */
    public static final List<String> RESERVED = List.of(
            PRINCIPAL_TYPE, USER_ID, USER_ROLES, SESSION_ID, SERVICE_ID, SERVICE_SCOPES);

    private IdentityHeaders() {
    }
}
