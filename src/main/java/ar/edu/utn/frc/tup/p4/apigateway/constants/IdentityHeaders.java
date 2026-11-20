package ar.edu.utn.frc.tup.p4.apigateway.constants;

import java.util.List;

/** Reserved identity headers stripped before authoritative values are injected. */
public final class IdentityHeaders {

    /** Header carrying the principal type. */
    public static final String PRINCIPAL_TYPE = "X-Principal-Type";
    /** Header carrying the user id. */
    public static final String USER_ID = "X-User-Id";
    /** Header carrying the validated organization id. */
    public static final String ORGANIZATION_ID = "X-Organization-Id";
    /** Header carrying the actor delegated by a service token. */
    public static final String DELEGATED_USER = "X-Delegated-User";
    /** Raw client header that must never be forwarded. */
    public static final String ON_BEHALF_OF = "on_behalf_of";
    /** Header carrying the user roles. */
    public static final String USER_ROLES = "X-User-Roles";
    /** Header carrying the validated user session id. */
    public static final String SESSION_ID = "X-Session-Id";
    /** Header carrying the service id. */
    public static final String SERVICE_ID = "X-Service-Id";
    /** Header carrying the service scopes. */
    public static final String SERVICE_SCOPES = "X-Service-Scopes";
    /** Header carrying the assessment attempt identifier. */
    public static final String ATTEMPT_ID = "X-Attempt-Id";
    /** Header carrying the assessment scopes. */
    public static final String ASSESSMENT_SCOPES = "X-Assessment-Scopes";
    /** Header carrying the client id of the agent that acts for the person. */
    public static final String AGENT_CLIENT_ID = "X-Agent-Client-Id";
    /** Header carrying the agent scopes granted by the signed token. */
    public static final String AGENT_SCOPES = "X-Agent-Scopes";
    /** Header carrying the request id. */
    public static final String REQUEST_ID = "X-Request-Id";

    /**
     * Headers the Gateway ALWAYS strips before injecting. Anti-spoofing.
     * traceparent is NOT here: the incoming one is accepted (W3C Trace
     * Context), except invalid zero ids, because overwriting a valid one
     * splits the trace in two right at the edge.
     */
    public static final List<String> RESERVED = List.of(
            PRINCIPAL_TYPE, USER_ID, ORGANIZATION_ID, DELEGATED_USER, ON_BEHALF_OF,
            USER_ROLES, SESSION_ID,
            SERVICE_ID, SERVICE_SCOPES, ATTEMPT_ID, ASSESSMENT_SCOPES,
            AGENT_CLIENT_ID, AGENT_SCOPES);

    private IdentityHeaders() {
    }
}
