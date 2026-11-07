package ar.edu.utn.frc.tup.p4.apigateway.routing;

/** Organization-context class assigned to a gateway route. */
public enum OrganizationRouteClass {

    /** Route requires no identity at the gateway. */
    PUBLIC,

    /** Route belongs to platform operations and may omit organization context. */
    PLATFORM,

    /** Authenticated service route that does not require an organization. */
    SERVICE_ORGLESS,

    /** Service route that requires a signed organization context. */
    SERVICE_TENANT,

    /**
     * Internal service route: only a client-credentials service token with a
     * signed organization context may pass. Person and assessment tokens are
     * rejected at the gateway.
     */
    SERVICE_INTERNAL
}
