package ar.edu.utn.frc.tup.p4.apigateway.filters;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.AssessmentTransportProperties;
import ar.edu.utn.frc.tup.p4.apigateway.constants.GatewayErrorCode;
import ar.edu.utn.frc.tup.p4.apigateway.constants.PrincipalType;
import ar.edu.utn.frc.tup.p4.apigateway.security.PrincipalContext;
import ar.edu.utn.frc.tup.p4.apigateway.routing.AssessmentTransportRoutes;
import ar.edu.utn.frc.tup.p4.apigateway.web.ProblemWriter;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Admits special transfers through independent, nonblocking concurrency
 * lanes.
 */
@Component
public final class AssessmentTransportAdmissionFilter implements GlobalFilter, Ordered {

    /**
     * Exchange attribute storing the permit released after the response body
     * completes.
     */
    public static final String PERMIT_ATTRIBUTE = "gateway.assessmentTransportPermit";

    /** Runs immediately before the ordinary bulkhead. */
    private static final int FILTER_ORDER = 89;

    /** RFC 9457 title for a disabled staged route. */
    private static final String NOT_FOUND_TITLE = "Route not found";

    /** RFC 9457 detail for a disabled staged route. */
    private static final String NOT_FOUND_DETAIL = "The requested route does not exist.";

    /** RFC 9457 title for a saturated transfer lane. */
    private static final String OVERLOADED_TITLE = "Service temporarily busy";

    /** RFC 9457 detail for a saturated transfer lane. */
    private static final String OVERLOADED_DETAIL = "Try again in a few seconds.";

    /** RFC 9457 title for a principal that may not use the transfer lane. */
    private static final String FORBIDDEN_TITLE = "Access denied";

    /** RFC 9457 detail for a principal that may not use the transfer lane. */
    private static final String FORBIDDEN_DETAIL = "The token is not valid for this transfer.";

    /** Scope an assessment token needs for Git transfers. */
    private static final String GIT_SCOPE = "assessment.git";

    /** Scope an assessment token needs for AI/SSE transfers. */
    private static final String SSE_SCOPE = "assessment.ai";

    /** Git transfers have a separate semaphore from all generic routes. */
    private final Semaphore gitPermits;

    /** Future SSE responses use a separate semaphore from Git and generic routes. */
    private final Semaphore ssePermits;

    /** Transport settings. */
    private final AssessmentTransportProperties properties;

    /** Writes the admission rejections. */
    private final ProblemWriter problems;

    /**
     * Creates the dedicated per-process semaphores.
     *
     * @param transportProperties independent Git and SSE capacities and retry delays
     * @param problemWriter writer of the rejection responses
     */
    public AssessmentTransportAdmissionFilter(AssessmentTransportProperties transportProperties,
                                              ProblemWriter problemWriter) {
        this.properties = transportProperties;
        this.problems = problemWriter;
        this.gitPermits = new Semaphore(transportProperties.gitMaxConcurrent());
        this.ssePermits = new Semaphore(transportProperties.sseMaxConcurrent());
    }

    /**
     * Admits a special transport request or returns its configured problem
     * response.
     *
     * @param exchange current gateway exchange
     * @param chain remaining gateway filter chain
     * @return completion of the admitted request or rejection response
     */
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        String profile = AssessmentTransportRoutes.profile(exchange);
        if (profile == null) {
            return chain.filter(exchange);
        }
        if (AssessmentTransportRoutes.SSE.equals(profile) && !properties.sseEnabled()) {
            return problems.write(exchange, GatewayErrorCode.ROUTE_NOT_FOUND,
                    NOT_FOUND_TITLE, NOT_FOUND_DETAIL);
        }

        if (!mayUse(exchange, profile)) {
            return problems.write(exchange, GatewayErrorCode.FORBIDDEN,
                    FORBIDDEN_TITLE, FORBIDDEN_DETAIL);
        }

        Semaphore semaphore = AssessmentTransportRoutes.GIT.equals(profile) ? gitPermits : ssePermits;
        if (!semaphore.tryAcquire()) {
            return problems.withRetryAfter(exchange, GatewayErrorCode.GATEWAY_SERVICE_OVERLOADED,
                    OVERLOADED_TITLE, OVERLOADED_DETAIL,
                    properties.overloadRetryAfter());
        }

        Permit permit = new Permit(semaphore);
        exchange.getAttributes().put(PERMIT_ATTRIBUTE, permit);
        return chain.filter(exchange);
    }

    /**
     * Only an assessment or service token with the lane scope may take a permit,
     * so user tokens, which carry no scopes, cannot exhaust the capacity.
     *
     * @param exchange current gateway exchange
     * @param profile transport profile of the matched route
     * @return whether the principal may use the lane
     */
    private boolean mayUse(ServerWebExchange exchange, String profile) {
        Jwt jwt = exchange.getAttribute(PrivateRouteGuard.ATTR_JWT);
        String type = jwt == null ? null : jwt.getClaimAsString("type");
        if (!PrincipalType.ASSESSMENT.matches(type) && !PrincipalType.SERVICE.matches(type)) {
            return false;
        }
        String required = AssessmentTransportRoutes.GIT.equals(profile) ? GIT_SCOPE : SSE_SCOPE;
        return PrincipalContext.from(jwt).scopes().contains(required);
    }


    /**
     * Returns the admission filter position immediately before the ordinary bulkhead.
     *
     * @return global filter order
     */
    @Override
    public int getOrder() {
        return FILTER_ORDER;
    }

    /** Idempotent permit holder so all terminal paths are safe. */
    public static final class Permit {

        /** Semaphore returned exactly once when the response lifecycle ends. */
        private final Semaphore laneSemaphore;

        /** Guards against multiple release calls on terminal paths. */
        private final AtomicBoolean released = new AtomicBoolean();

        /**
         * Creates a permit for one admitted lane request.
         *
         * @param semaphore lane capacity returned when the response completes
         */
        private Permit(Semaphore semaphore) {
            this.laneSemaphore = semaphore;
        }

        /** Releases capacity once. */
        public void release() {
            if (released.compareAndSet(false, true)) {
                laneSemaphore.release();
            }
        }

        /**
         * Tells lifecycle observers whether this permit has been returned.
         *
         * @return whether capacity has already been returned
         */
        public boolean isReleased() {
            return released.get();
        }
    }
}
