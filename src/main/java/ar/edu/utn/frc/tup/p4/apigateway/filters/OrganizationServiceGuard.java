package ar.edu.utn.frc.tup.p4.apigateway.filters;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.GatewayRoutingProperties;
import ar.edu.utn.frc.tup.p4.apigateway.config.properties.OrganizationProperties;
import ar.edu.utn.frc.tup.p4.apigateway.constants.ErrorTypes;
import ar.edu.utn.frc.tup.p4.apigateway.constants.PrincipalType;
import ar.edu.utn.frc.tup.p4.apigateway.repository.OrganizationStateRepository;
import ar.edu.utn.frc.tup.p4.apigateway.repository.OrganizationStateRepository.OrganizationState;
import ar.edu.utn.frc.tup.p4.apigateway.web.ProblemDetails;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.core.Ordered;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.List;

/**
 * Enforces organization context, live status, and the coarse D-O2 service
 * allowlist after route resolution. It reads only signed claims and the public
 * service path segment; it does not inspect a resource id, query, or body.
 */
@Component
public final class OrganizationServiceGuard implements GlobalFilter, Ordered {

    private static final Logger LOG = LoggerFactory.getLogger(OrganizationServiceGuard.class);

    /** Position after audience validation and before identity propagation. */
    public static final int ORDER = 65;
    /** Default public API prefix used when routing configuration omits one. */
    private static final String API_PREFIX = "/api";
    /** Counter for internal organization guard rejection diagnostics. */
    private static final String REJECTIONS_METRIC = "gateway.organization.service.guard.rejections";
    /** Safe segment value used when a request cannot be mapped to a registered service. */
    private static final String UNKNOWN_SEGMENT = "unknown";
    /** Organization status read failures are retryable, not authentication failures. */
    private static final Duration RETRY_AFTER = Duration.ofSeconds(5);
    /** A no-organization person may use the platform namespace and self projection. */
    private static final AntPathMatcher PLATFORM_PATHS = new AntPathMatcher();
    /** Platform account routes do not carry an organization claim. */
    private static final String PLATFORM_ROUTE = "/api/users/platform/**";
    /** Platform administration endpoints for the registered Notifications segment. */
    private static final String NOTIFICATIONS_ADMIN_ROUTE = "/api/notifications/admin/**";
    /** Platform AI monitoring endpoints of the registered LLM segment. */
    private static final String LLM_ADMIN_ROUTE = "/api/llm/admin/**";
    /** Global audit endpoint owned by the platform Backoffice account namespace. */
    private static final String BACKOFFICE_AUDIT_ROUTE = "/api/backoffice/audit/**";
    /** Account self-service and permission management also support platform accounts. */
    private static final List<String> PLATFORM_ACCOUNT_ROUTES = List.of(
            NOTIFICATIONS_ADMIN_ROUTE, LLM_ADMIN_ROUTE, BACKOFFICE_AUDIT_ROUTE,
            "/api/users/me", "/api/users/me/**", "/api/users/auth/**",
            "/api/users/permissions/catalogue", "/api/users/packs", "/api/users/packs/**",
            "/api/users/access/**");

    /** Organization-to-service matrix used by the gate. */
    private final OrganizationProperties organizations;
    /** Route configuration used to derive the public segment. */
    private final GatewayRoutingProperties routing;
    /** Redis-backed, briefly cached organization status reader. */
    private final OrganizationStateRepository organizationStates;
    /** Registry for low-cardinality rejection counters. */
    private final MeterRegistry meterRegistry;

    /**
     * Creates the route-level organization gate.
     *
     * @param organizationProperties configured organization service matrix
     * @param routingProperties public service path conventions
     * @param organizationStateRepository live organization state reader
     * @param registry Micrometer registry for guard diagnostics
     */
    public OrganizationServiceGuard(OrganizationProperties organizationProperties,
                                    GatewayRoutingProperties routingProperties,
                                    OrganizationStateRepository organizationStateRepository,
                                    MeterRegistry registry) {
        this.organizations = organizationProperties;
        this.routing = routingProperties;
        this.organizationStates = organizationStateRepository;
        this.meterRegistry = registry;
    }

    /**
     * Rejects organization-person requests without organization context, reads
     * the current organization status, and checks the route-level service matrix.
     *
     * @param exchange current request and resolved route
     * @param chain remaining gateway filters and route dispatch
     * @return the downstream result or a uniform problem-details rejection
     */
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        if (Boolean.TRUE.equals(exchange.getAttribute(PublicRouteGuard.ATTR_IS_PUBLIC))) {
            return chain.filter(exchange);
        }

        Jwt jwt = exchange.getAttribute(PrivateRouteGuard.ATTR_JWT);
        if (jwt == null) {
            return chain.filter(exchange);
        }

        String path = exchange.getRequest().getPath().value();
        boolean hasOrganizationClaim = jwt.getClaims().containsKey("org_id");
        if (!hasOrganizationClaim) {
            if (PrincipalType.USER.matches(jwt.getClaimAsString("type")) && !platformRoute(path)) {
                return ProblemDetails.write(exchange, HttpStatus.NOT_FOUND, ErrorTypes.ROUTE_NOT_FOUND,
                        "Route not found", "The requested route does not exist.");
            }
            return chain.filter(exchange);
        }

        Object claim = jwt.getClaims().get("org_id");
        String organizationId = claim instanceof String value ? value.trim() : "";
        if (organizationId.isBlank()) {
            return missingOrganization(exchange);
        }

        return organizationStates.findOrganizationState(organizationId)
                .flatMap(state -> handleState(exchange, chain, jwt, organizationId, state));
    }

    private Mono<Void> handleState(ServerWebExchange exchange, GatewayFilterChain chain, Jwt jwt,
                                   String organizationId, OrganizationState state) {
        if (state instanceof OrganizationState.Suspended) {
            recordRejection(RejectionReason.SUSPENDED, organizationId, diagnosticSegment(exchange));
            return ProblemDetails.write(exchange, HttpStatus.UNAUTHORIZED, ErrorTypes.SESSION_CLOSED,
                    "Organización suspendida", "Volvé a iniciar sesión cuando la organización se reactive.");
        }
        if (state instanceof OrganizationState.Unavailable) {
            recordRejection(RejectionReason.STATUS_MISSING, organizationId, diagnosticSegment(exchange));
            return ProblemDetails.withRetryAfter(exchange, HttpStatus.SERVICE_UNAVAILABLE,
                    ErrorTypes.SERVICE_UNAVAILABLE, "No se pudo verificar la organización",
                    "Intentá nuevamente en unos segundos.", RETRY_AFTER);
        }

        String serviceSegment = serviceSegment(exchange);
        if (serviceSegment.isBlank()) {
            recordRejection(RejectionReason.ROUTE_UNKNOWN, organizationId, UNKNOWN_SEGMENT);
            return ProblemDetails.write(exchange, HttpStatus.NOT_FOUND, ErrorTypes.ROUTE_NOT_FOUND,
                    "Route not found", "The requested route does not exist.");
        }
        if (organizations.serviceEnabled(organizationId, serviceSegment)) {
            return chain.filter(exchange);
        }

        recordRejection(RejectionReason.SERVICE_DISABLED, organizationId, serviceSegment);
        return ProblemDetails.write(exchange, HttpStatus.NOT_FOUND, ErrorTypes.ROUTE_NOT_FOUND,
                "Route not found", "The requested route does not exist.");
    }

    private Mono<Void> missingOrganization(ServerWebExchange exchange) {
        return ProblemDetails.write(exchange, HttpStatus.UNAUTHORIZED, ErrorTypes.NOT_AUTHENTICATED,
                "No autenticado", "El token no incluye una organización válida para esta ruta.");
    }

    private boolean platformRoute(String path) {
        return PLATFORM_PATHS.match(PLATFORM_ROUTE, path)
                || PLATFORM_ACCOUNT_ROUTES.stream().anyMatch(pattern -> PLATFORM_PATHS.match(pattern, path));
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

    private String diagnosticSegment(ServerWebExchange exchange) {
        if (routing.serviceIdSuffix() == null || routing.serviceIdSuffix().isBlank()) {
            return UNKNOWN_SEGMENT;
        }
        String segment = serviceSegment(exchange);
        return segment.isBlank() ? UNKNOWN_SEGMENT : segment;
    }

    private void recordRejection(RejectionReason reason, String organizationId, String serviceSegment) {
        meterRegistry.counter(REJECTIONS_METRIC, "reason", reason.tag).increment();
        if (reason.warnLevel) {
            LOG.atWarn()
                    .addKeyValue("reason", reason.tag)
                    .addKeyValue("organization_id", organizationId)
                    .addKeyValue("segment", serviceSegment)
                    .log("Organization service guard rejected request");
        } else {
            LOG.atInfo()
                    .addKeyValue("reason", reason.tag)
                    .addKeyValue("organization_id", organizationId)
                    .addKeyValue("segment", serviceSegment)
                    .log("Organization service guard rejected request");
        }
    }

    private enum RejectionReason {
        STATUS_MISSING("status-missing", true),
        SUSPENDED("suspended", false),
        SERVICE_DISABLED("service-disabled", false),
        ROUTE_UNKNOWN("route-unknown", true);

        private final String tag;
        private final boolean warnLevel;

        RejectionReason(String tag, boolean warnLevel) {
            this.tag = tag;
            this.warnLevel = warnLevel;
        }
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
