package ar.edu.utn.frc.tup.p4.apigateway.routing;

import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.web.server.ServerWebExchange;

/**
 * Stable route ids and metadata for the teacher local-Git integration.
 */
public final class TeacherGitRoutes {

    /** Route metadata key consumed by the teacher transport filters. */
    public static final String METADATA_KEY = "gateway.teacher-git-transport";

    /** Stable route id for the four Git Smart HTTP combinations. */
    public static final String GIT_ID = "teacher-git";

    /** Stable route id for the one-use bootstrap exchange. */
    public static final String EXCHANGE_ID = "teacher-git-exchange";

    /** Stable private route id for browser authorization management. */
    public static final String MANAGEMENT_ID = "teacher-git-authorizations";

    /** Bounded streaming Git transport profile. */
    public static final String GIT = "git";

    /** Small, bounded bootstrap exchange profile. */
    public static final String EXCHANGE = "exchange";

    /** Small bounded browser management profile; authentication remains required. */
    public static final String MANAGEMENT = "management";

    /**
     * Reads the transport profile from the resolved route's metadata.
     *
     * @param exchange current gateway exchange
     * @return profile name, or {@code null} for an ordinary or unresolved route
     */
    public static String profile(ServerWebExchange exchange) {
        Route route = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
        if (route == null) {
            return null;
        }
        Object profile = route.getMetadata().get(METADATA_KEY);
        return profile instanceof String value ? value : null;
    }

    private TeacherGitRoutes() {
    }
}
