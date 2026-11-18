package ar.edu.utn.frc.tup.p4.apigateway.filters;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.GatewayRoutingProperties;
import ar.edu.utn.frc.tup.p4.apigateway.config.properties.OrganizationProperties;
import ar.edu.utn.frc.tup.p4.apigateway.constants.GatewayErrorCode;
import ar.edu.utn.frc.tup.p4.apigateway.constants.PrincipalType;
import ar.edu.utn.frc.tup.p4.apigateway.repository.OrganizationStateRepository;
import ar.edu.utn.frc.tup.p4.apigateway.repository.OrganizationStateRepository.OrganizationState;
import ar.edu.utn.frc.tup.p4.apigateway.routing.OrganizationRouteClass;
import ar.edu.utn.frc.tup.p4.apigateway.web.ProblemWriter;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.core.Ordered;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;
import org.springframework.util.MultiValueMap;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Enforces organization context, live status, route classes, and the coarse
 * service allowlist after route resolution.
 */
@Component
@SuppressWarnings("PMD.GodClass")
public final class OrganizationServiceGuard implements GlobalFilter, Ordered {

    /** Structured diagnostics logger. */
    private static final Logger LOG = LoggerFactory.getLogger(OrganizationServiceGuard.class);

    /** Position after audience validation and before identity propagation. */
    public static final int ORDER = 65;
    /** Default public API prefix used when routing configuration omits one. */
    private static final String API_PREFIX = "/api";
    /** Counter for internal organization guard rejection diagnostics. */
    private static final String REJECTIONS_METRIC = "gateway.organization.service.guard.rejections";
    /** Safe segment value used when a request cannot be mapped to a registered service. */
    private static final String UNKNOWN_SEGMENT = "unknown";
    /** Minimum interval between WARN lines of one reason; repeats log at DEBUG. */
    private static final long WARN_INTERVAL_MILLIS = Duration.ofMinutes(1).toMillis();
    /** Organization status read failures are retryable, not authentication failures. */
    private static final Duration RETRY_AFTER = Duration.ofSeconds(5);
    /** The only query parameter accepted as an organization consistency check. */
    private static final String ORGANIZATION_QUERY = "organization_id";

    /** Organization-to-service matrix used by the gate. */
    private final OrganizationProperties organizations;
    /** Route classes and service path conventions. */
    private final GatewayRoutingProperties routing;
    /** Redis-backed, briefly cached organization status reader. */
    private final OrganizationStateRepository organizationStates;
    /** Shared RFC 9457 response writer. */
    private final ProblemWriter problems;
    /** One pre-registered counter per reason, so each exists at zero. */
    private final Map<RejectionReason, Counter> rejectionCounters = new EnumMap<>(RejectionReason.class);
    /** Epoch millis of the last WARN per reason; 0 means none yet. */
    private final Map<RejectionReason, AtomicLong> lastWarnMillis = new EnumMap<>(RejectionReason.class);

    /**
     * Creates the route-level organization gate.
     * @param organizationProperties configured organization service matrix
     * @param routingProperties route classes and public path conventions
     * @param organizationStateRepository live organization state reader
     * @param problemWriter shared problem response writer
     * @param registry Micrometer registry for guard diagnostics
     */
    public OrganizationServiceGuard(OrganizationProperties organizationProperties,
                                    GatewayRoutingProperties routingProperties,
                                    OrganizationStateRepository organizationStateRepository,
                                    ProblemWriter problemWriter,
                                    MeterRegistry registry) {
        this.organizations = organizationProperties;
        this.routing = routingProperties;
        this.organizationStates = organizationStateRepository;
        this.problems = problemWriter;
        Arrays.stream(RejectionReason.values()).forEach(reason -> register(registry, reason));
    }

    private void register(MeterRegistry registry, RejectionReason reason) {
        rejectionCounters.put(reason, registry.counter(REJECTIONS_METRIC, "reason", reason.tag));
        lastWarnMillis.put(reason, new AtomicLong());
    }

    /**
     * Enforces tenant context and compares the optional query to the signed
     * claim before reading organization status, keeping mismatches non-oracular.
     *
     * @param exchange current request and resolved route
     * @param chain remaining gateway filters and route dispatch
     * @return the downstream result or a uniform problem-details rejection
     */
    @Override
    @SuppressWarnings("PMD.CognitiveComplexity")
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        String path = exchange.getRequest().getPath().value();
        OrganizationRouteClass routeClass = routing.organizationRouteClass(path,
                exchange.getRequest().getMethod(),
                Boolean.TRUE.equals(exchange.getAttribute(PublicRouteGuard.ATTR_IS_PUBLIC)));
        if (routeClass == OrganizationRouteClass.PUBLIC) {
            return chain.filter(exchange);
        }

        Jwt jwt = exchange.getAttribute(PrivateRouteGuard.ATTR_JWT);
        if (jwt == null) {
            return chain.filter(exchange);
        }

        String serviceSegment = serviceSegment(exchange);
        if (routeClass == null) {
            if (serviceSegment.isBlank()) {
                return chain.filter(exchange);
            }
            return rejected(routeNotFound(exchange), RejectionReason.ROUTE_UNKNOWN,
                    normalizeUuid(jwt.getClaims().get("org_id")), serviceSegment, null);
        }

        boolean servicePrincipal = PrincipalType.SERVICE.matches(jwt.getClaimAsString("type"));
        if (routeClass == OrganizationRouteClass.SERVICE_INTERNAL && !servicePrincipal) {
            return serviceRouteOnly(exchange);
        }

        QueryOrganization queryOrganization = queryOrganization(exchange.getRequest().getQueryParams());
        if (queryOrganization.present() && !queryOrganization.valid()) {
            return malformedOrganizationQuery(exchange);
        }

        boolean userPrincipal = PrincipalType.USER.matches(jwt.getClaimAsString("type"));
        boolean agentPrincipal = PrincipalType.AGENT.matches(jwt.getClaimAsString("type"));
        boolean hasOrganizationClaim = jwt.getClaims().containsKey("org_id");
        String organizationId = normalizeUuid(jwt.getClaims().get("org_id"));
        boolean tenantRoute = routeClass == OrganizationRouteClass.SERVICE_TENANT
                || routeClass == OrganizationRouteClass.SERVICE_INTERNAL;

        if (servicePrincipal && tenantRoute && organizationId == null) {
            return organizationRequired(exchange);
        }
        if (hasOrganizationClaim && organizationId == null) {
            return missingOrganization(exchange);
        }
        if (queryOrganization.present()
                && (organizationId == null || !organizationId.equals(queryOrganization.organizationId()))) {
            return organizationMismatch(exchange);
        }

        if (organizationId == null) {
            // An agent always acts inside one organization, on every route class:
            // there is no platform-level agent and no default tenant.
            if (agentPrincipal) {
                return rejected(organizationRequired(exchange, "The agent token has no organization."),
                        RejectionReason.ORGANIZATION_CLAIM_MISSING, null,
                        diagnosticSegment(serviceSegment), null);
            }
            if (userPrincipal && routeClass != OrganizationRouteClass.PLATFORM) {
                return rejected(routeNotFound(exchange), RejectionReason.ORGANIZATION_CLAIM_MISSING,
                        null, diagnosticSegment(serviceSegment), null);
            }
            return chain.filter(exchange);
        }

        return organizationStates.findOrganizationState(organizationId)
                .flatMap(state -> handleState(exchange, chain, organizationId, serviceSegment, state));
    }

    private Mono<Void> handleState(ServerWebExchange exchange, GatewayFilterChain chain,
                                   String organizationId, String serviceSegment, OrganizationState state) {
        if (state instanceof OrganizationState.Suspended) {
            return rejected(problems.write(exchange, GatewayErrorCode.USERS_SESSION_CLOSED,
                    "Organización suspendida", "Volvé a iniciar sesión cuando la organización se reactive."),
                    RejectionReason.SUSPENDED, organizationId, diagnosticSegment(serviceSegment), null);
        }
        if (state instanceof OrganizationState.Unavailable unavailable) {
            RejectionReason reason = unavailable.cause() instanceof OrganizationStateRepository.StatusMissingException
                    ? RejectionReason.STATUS_MISSING : RejectionReason.STATUS_ERROR;
            return rejected(problems.withRetryAfter(exchange, GatewayErrorCode.SERVICE_UNAVAILABLE,
                    "No se pudo verificar la organización", "Intentá nuevamente en unos segundos.", RETRY_AFTER),
                    reason, organizationId, diagnosticSegment(serviceSegment), unavailable.cause());
        }

        if (organizations.serviceEnabled(organizationId, serviceSegment)) {
            return chain.filter(exchange);
        }

        return rejected(routeNotFound(exchange),
                serviceSegment.isBlank() ? RejectionReason.SEGMENT_UNRESOLVED : RejectionReason.SERVICE_DISABLED,
                organizationId, diagnosticSegment(serviceSegment), null);
    }

    private Mono<Void> organizationRequired(ServerWebExchange exchange) {
        return problems.write(exchange, GatewayErrorCode.GATEWAY_ORGANIZATION_REQUIRED,
                "Organización requerida", "El token de servicio no incluye una organización para esta ruta.");
    }

    private Mono<Void> organizationRequired(ServerWebExchange exchange, String detail) {
        return problems.write(exchange, GatewayErrorCode.GATEWAY_ORGANIZATION_REQUIRED,
                "Organización requerida", detail);
    }

    private Mono<Void> serviceRouteOnly(ServerWebExchange exchange) {
        return problems.write(exchange, GatewayErrorCode.FORBIDDEN,
                "Access denied", "Only a service token can call this internal route.");
    }

    private Mono<Void> organizationMismatch(ServerWebExchange exchange) {
        return problems.write(exchange, GatewayErrorCode.GATEWAY_ORGANIZATION_MISMATCH,
                "Organización no coincide", "organization_id no coincide con la organización del token.");
    }

    private Mono<Void> malformedOrganizationQuery(ServerWebExchange exchange) {
        return problems.withStatus(exchange, GatewayErrorCode.GATEWAY_REQUEST_REJECTED,
                HttpStatus.BAD_REQUEST, "Solicitud inválida", "organization_id debe ser un UUID válido.");
    }

    private Mono<Void> missingOrganization(ServerWebExchange exchange) {
        return problems.write(exchange, GatewayErrorCode.UNAUTHENTICATED,
                "No autenticado", "El token no incluye una organización válida para esta ruta.");
    }

    private Mono<Void> routeNotFound(ServerWebExchange exchange) {
        return problems.write(exchange, GatewayErrorCode.ROUTE_NOT_FOUND,
                "Route not found", "The requested route does not exist.");
    }

    private QueryOrganization queryOrganization(MultiValueMap<String, String> queryParams) {
        if (!queryParams.containsKey(ORGANIZATION_QUERY)) {
            return QueryOrganization.absent();
        }
        List<String> values = queryParams.get(ORGANIZATION_QUERY);
        if (values == null || values.size() != 1) {
            return QueryOrganization.invalid();
        }
        String organizationId = normalizeUuid(values.getFirst());
        return organizationId == null ? QueryOrganization.invalid()
                : QueryOrganization.valid(organizationId);
    }

    private static String normalizeUuid(Object value) {
        return OrganizationIds.canonical(value);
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

    private static String diagnosticSegment(String serviceSegment) {
        return serviceSegment.isBlank() ? UNKNOWN_SEGMENT : serviceSegment;
    }

    // Counts and logs a rejection only once its response has been written.
    private Mono<Void> rejected(Mono<Void> response, RejectionReason reason, String organizationId,
                                String serviceSegment, Throwable cause) {
        return response.doOnSuccess(ignored -> recordRejection(reason, organizationId, serviceSegment, cause));
    }

    private void recordRejection(RejectionReason reason, String organizationId, String serviceSegment,
                                 Throwable cause) {
        rejectionCounters.get(reason).increment();
        var event = LOG.makeLoggingEventBuilder(levelFor(reason))
                .addKeyValue("reason", reason.tag)
                .addKeyValue("segment", serviceSegment);
        if (organizationId != null) {
            event = event.addKeyValue("organization_id", organizationId);
        }
        if (cause != null) {
            event = event.addKeyValue("cause", describe(cause));
        }
        event.log("Organization service guard rejected request");
    }

    // WARN at most once per interval per reason; repeats drop to DEBUG.
    private Level levelFor(RejectionReason reason) {
        if (!reason.warnLevel) {
            return Level.INFO;
        }
        AtomicLong last = lastWarnMillis.get(reason);
        long now = System.currentTimeMillis();
        long previous = last.get();
        boolean due = previous == 0 || now - previous >= WARN_INTERVAL_MILLIS;
        return due && last.compareAndSet(previous, now) ? Level.WARN : Level.DEBUG;
    }

    private static String describe(Throwable cause) {
        return cause.getClass().getSimpleName() + ": " + cause.getMessage();
    }

    /** Why the guard rejected a request, as a metric tag and a log level. */
    private enum RejectionReason {
        /** The organization status key is absent. */
        STATUS_MISSING("status-missing", true),
        /** The status read failed (Redis error or timeout) or the stored value is invalid. */
        STATUS_ERROR("status-error", true),
        /** The organization is suspended. */
        SUSPENDED("suspended", false),
        /** The organization has the requested service disabled. */
        SERVICE_DISABLED("service-disabled", false),
        /** The path resolves to a service segment but declares no organization route class. */
        ROUTE_UNKNOWN("route-unknown", true),
        /** No resolved route, or the path segment differs from the routed service. */
        SEGMENT_UNRESOLVED("segment-unresolved", true),
        /** A user token without an organization claim called a non-platform route. */
        ORGANIZATION_CLAIM_MISSING("organization-claim-missing", false);

        /** Low-cardinality metric tag value. */
        private final String tag;
        /** Whether the rejection is logged as a warning instead of info. */
        private final boolean warnLevel;

        RejectionReason(String reasonTag, boolean warn) {
            this.tag = reasonTag;
            this.warnLevel = warn;
        }
    }

    /**
     * @return this filter's pipeline order
     */
    @Override
    public int getOrder() {
        return ORDER;
    }

    private record QueryOrganization(boolean present, boolean valid, String organizationId) {

        private static QueryOrganization absent() {
            return new QueryOrganization(false, true, null);
        }

        private static QueryOrganization invalid() {
            return new QueryOrganization(true, false, null);
        }

        private static QueryOrganization valid(String organizationId) {
            return new QueryOrganization(true, true, organizationId);
        }
    }
}
