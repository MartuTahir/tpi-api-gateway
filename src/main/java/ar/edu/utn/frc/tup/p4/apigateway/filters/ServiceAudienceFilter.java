package ar.edu.utn.frc.tup.p4.apigateway.filters;

import ar.edu.utn.frc.tup.p4.apigateway.constants.GatewayErrorCode;
import ar.edu.utn.frc.tup.p4.apigateway.constants.PrincipalType;
import ar.edu.utn.frc.tup.p4.apigateway.security.AgentTokenShapeValidator;
import ar.edu.utn.frc.tup.p4.apigateway.web.ProblemWriter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.core.Ordered;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Locale;

/**
 * Pipeline step 7 - @Order(6) - DEC-04 - NOT in the manifest.
 *
 * Why it does not live in Spring Security: the Security chain runs BEFORE the
 * route is resolved, so the destination is not known yet. This filter is
 * post-routing, and that is why it can compare `aud` against the already
 * resolved serviceId.
 */
@Component
public class ServiceAudienceFilter implements GlobalFilter, Ordered {

    /** Filter position after route resolution. */
    private static final int FILTER_ORDER = 60;

    /** Logger for service-token audience rejections. */
    private static final Logger LOG = LoggerFactory.getLogger(ServiceAudienceFilter.class);

    /** Writes the audience rejections. */
    private final ProblemWriter problems;

    /**
     * Creates the filter with the writer of its rejections.
     *
     * @param problemWriter writer of the 401 and 403 problem responses
     */
    public ServiceAudienceFilter(ProblemWriter problemWriter) {
        this.problems = problemWriter;
    }

    /**
     * Validates a service or assessment token against the resolved destination.
     * Overrides must preserve fail-closed handling for unresolved routes.
     * @param exchange current server exchange
     * @param chain remaining gateway filter chain
     * @return completion signal for the request
     */
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        Jwt jwt = exchange.getAttribute(PrivateRouteGuard.ATTR_JWT);
        if (jwt == null) {
            return chain.filter(exchange);
        }

        String type = jwt.getClaimAsString("type");
        if (PrincipalType.ASSESSMENT.matches(type)) {
            return validateAssessmentAudience(exchange, chain, jwt);
        }
        if (PrincipalType.SERVICE.matches(type)) {
            return validateServiceAudience(exchange, chain, jwt);
        }
        if (PrincipalType.AGENT.matches(type)) {
            return validateAgentAudience(exchange, chain, jwt);
        }
        // A person token carries no aud, and must not be affected (DEC-36).
        return chain.filter(exchange);
    }

    private Mono<Void> validateServiceAudience(ServerWebExchange exchange, GatewayFilterChain chain,
                                               Jwt jwt) {
        Route route = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
        if (route == null) {
            // Should not happen: RoutePredicateHandlerMapping sets it BEFORE the
            // GlobalFilter chain starts. If it does happen, fail closed.
            LOG.error("GATEWAY_ROUTE_ATTR missing at order 60 - see PipelineOrderIT");
            return reject(exchange, "Could not determine the destination.");
        }

        String destination = route.getUri().getHost() == null
                ? "" : route.getUri().getHost().toLowerCase(Locale.ROOT);
        List<String> aud = jwt.getAudience();
        if (aud == null || aud.isEmpty()) {
            LOG.warn("AUD_REJECTED reason=aud-missing client={} destination={}",
                    jwt.getSubject(), destination);
            return reject(exchange, "The service token does not declare a destination.");
        }
        if (!aud.contains(destination)) {
            LOG.warn("AUD_REJECTED reason=aud-mismatch client={} aud={} destination={}",
                    jwt.getSubject(), aud, destination);
            return reject(exchange, "The token was not issued for this destination.");
        }
        return chain.filter(exchange);
    }

    // An agent token is valid for the gateway as a whole, so its audience is
    // the fixed resource id and is NOT compared with the routed service.
    private Mono<Void> validateAgentAudience(ServerWebExchange exchange, GatewayFilterChain chain,
                                             Jwt jwt) {
        List<String> audiences = jwt.getAudience();
        if (audiences == null || audiences.size() != 1
                || !AgentTokenShapeValidator.AUDIENCE.equals(audiences.getFirst())) {
            LOG.warn("AUD_REJECTED reason=agent-aud-invalid aud={}", audiences);
            return reject(exchange, "The agent token was not issued for this gateway.");
        }
        return chain.filter(exchange);
    }

    private Mono<Void> validateAssessmentAudience(ServerWebExchange exchange,
                                                  GatewayFilterChain chain, Jwt jwt) {
        Route route = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
        if (route == null) {
            LOG.error("GATEWAY_ROUTE_ATTR missing at order 60 - see PipelineOrderIT");
            return rejectAssessment(exchange, "No se pudo determinar el destino del intento.");
        }

        String destination = route.getUri().getHost() == null
                ? "" : route.getUri().getHost().toLowerCase(Locale.ROOT);
        List<String> audiences = jwt.getAudience();
        if (audiences == null || audiences.size() != 1
                || audiences.getFirst() == null || audiences.getFirst().isBlank()) {
            LOG.warn("AUD_REJECTED reason=assessment-aud-not-single destination={}", destination);
            return rejectAssessment(exchange, "La audiencia del token del intento no es válida.");
        }
        if (!audiences.getFirst().equals(destination)) {
            LOG.warn("AUD_REJECTED reason=aud-mismatch client={} aud={} destination={}",
                    jwt.getSubject(), audiences, destination);
            return reject(exchange, "The token was not issued for this destination.");
        }
        return chain.filter(exchange);
    }

    private Mono<Void> reject(ServerWebExchange exchange, String detail) {
        return problems.write(exchange, GatewayErrorCode.GATEWAY_INVALID_AUDIENCE,
                "Invalid audience", detail);
    }

    private Mono<Void> rejectAssessment(ServerWebExchange exchange, String detail) {
        return problems.write(exchange, GatewayErrorCode.UNAUTHENTICATED,
                "No autenticado", detail);
    }

    /**
     * Returns the filter position after route resolution.
     * Overrides must keep this filter after routing and before downstream
     * request dispatch.
     *
     * @return filter order
     */
    @Override
    public int getOrder() {
        return FILTER_ORDER;
    }
}
