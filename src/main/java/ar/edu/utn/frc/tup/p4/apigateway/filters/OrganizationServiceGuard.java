package ar.edu.utn.frc.tup.p4.apigateway.filters;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.GatewayRoutingProperties;
import ar.edu.utn.frc.tup.p4.apigateway.config.properties.OrganizationProperties;
import ar.edu.utn.frc.tup.p4.apigateway.constants.ErrorTypes;
import ar.edu.utn.frc.tup.p4.apigateway.web.ProblemDetails;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.core.Ordered;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * Enforces the coarse D-O2 service allowlist after route resolution. It reads
 * only the signed organization claim and the public service path segment; it
 * does not inspect a resource id, query, or request body.
 */
@Component
public final class OrganizationServiceGuard implements GlobalFilter, Ordered {

    /** Position after audience validation and before identity propagation. */
    public static final int ORDER = 65;
    /** Default public API prefix used when routing configuration omits one. */
    private static final String API_PREFIX = "/api";

    /** Organization-to-service matrix used by the gate. */
    private final OrganizationProperties organizations;
    /** Route configuration used to derive the public segment. */
    private final GatewayRoutingProperties routing;

    /**
     * Creates the route-level organization gate.
     *
     * @param organizationProperties configured organization service matrix
     * @param routingProperties public service path conventions
     */
    public OrganizationServiceGuard(OrganizationProperties organizationProperties,
                                    GatewayRoutingProperties routingProperties) {
        this.organizations = organizationProperties;
        this.routing = routingProperties;
    }

    /**
     * Rejects private routed requests whose organization has not enabled the
     * matched service segment.
     *
     * @param exchange current request and resolved route
     * @param chain remaining gateway filters and route dispatch
     * @return the downstream result or the gateway's generic not-found problem
     */
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        if (Boolean.TRUE.equals(exchange.getAttribute(PublicRouteGuard.ATTR_IS_PUBLIC))) {
            return chain.filter(exchange);
        }

        Jwt jwt = exchange.getAttribute(PrivateRouteGuard.ATTR_JWT);
        if (jwt == null || !jwt.getClaims().containsKey("org_id")) {
            return chain.filter(exchange);
        }

        Object claim = jwt.getClaims().get("org_id");
        String organizationId = claim instanceof String value ? value.trim() : "";
        String serviceSegment = serviceSegment(exchange);
        Object slugClaim = jwt.getClaims().get("org_slug");
        String organizationSlug = slugClaim instanceof String value ? value.trim() : null;
        if (organizations.serviceEnabled(organizationId, organizationSlug, serviceSegment)) {
            return chain.filter(exchange);
        }

        return ProblemDetails.write(exchange, HttpStatus.NOT_FOUND, ErrorTypes.ROUTE_NOT_FOUND,
                "Route not found", "The requested route does not exist.");
    }

    private String serviceSegment(ServerWebExchange exchange) {
        Route route = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
        if (route == null || route.getUri().getHost() == null) {
            return "";
        }

        String pathPrefix = routing.pathPrefix();
        if (pathPrefix == null || pathPrefix.isBlank()) {
            pathPrefix = API_PREFIX;
        }
        String normalizedPrefix = pathPrefix.endsWith("/")
                ? pathPrefix.substring(0, pathPrefix.length() - 1) : pathPrefix;
        String prefix = normalizedPrefix + "/";
        String path = exchange.getRequest().getPath().value();
        if (!path.startsWith(prefix)) {
            return "";
        }

        String remainder = path.substring(prefix.length());
        int slash = remainder.indexOf('/');
        if (slash == 0) {
            return "";
        }
        String requestedSegment = slash < 0 ? remainder : remainder.substring(0, slash);
        if (requestedSegment.isBlank()) {
            return "";
        }
        String routeSegment = routing.serviceIdToPathSegment(route.getUri().getHost());
        return routeSegment.equalsIgnoreCase(requestedSegment) ? requestedSegment : "";
    }

    /**
     * Returns the order after audience validation and before identity injection.
     *
     * @return this filter's pipeline order
     */
    @Override
    public int getOrder() {
        return ORDER;
    }
}
