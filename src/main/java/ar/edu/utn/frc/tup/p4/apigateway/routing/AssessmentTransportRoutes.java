package ar.edu.utn.frc.tup.p4.apigateway.routing;

import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.web.server.ServerWebExchange;

/** Shared route ids and metadata for the special assessment transport profiles. */
public final class AssessmentTransportRoutes {

    /** Route metadata key consumed by the transport filters. */
    public static final String METADATA_KEY = "gateway.assessment-transport";

    /** Stable route id for Git Smart HTTP. */
    public static final String GIT_ID = "assessment-git";

    /** Stable route id for the staged AI/SSE profile. */
    public static final String SSE_ID = "assessment-ai-sse";

    /** Service path segment is distinct from the discovery service id. */
    public static final String GIT_PATH = "/api/practical-challenge/assessment/git/**";

    /** Dedicated Git admission profile. */
    public static final String GIT = "git";

    /** Dedicated SSE admission profile. */
    public static final String SSE = "sse";

    /**
     * Reads the transport profile from the resolved route's metadata.
     * @param exchange current gateway exchange
     * @return profile name, or null for an ordinary or unresolved route
     */
    public static String profile(ServerWebExchange exchange) {
        Route route = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
        if (route == null) {
            return null;
        }
        Object profile = route.getMetadata().get(METADATA_KEY);
        return profile instanceof String value ? value : null;
    }

    private AssessmentTransportRoutes() {
    }
}
