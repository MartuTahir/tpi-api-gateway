package ar.edu.utn.frc.tup.p4.apigateway.filters;

import ar.edu.utn.frc.tup.p4.apigateway.constants.ErrorTypes;
import ar.edu.utn.frc.tup.p4.apigateway.constants.PrincipalType;
import ar.edu.utn.frc.tup.p4.apigateway.web.ProblemDetails;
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
// Stateless bean with no dependencies to inject.
@SuppressWarnings("PMD.AtLeastOneConstructor")
@Component
public class ServiceAudienceFilter implements GlobalFilter, Ordered {

    /** Filter position after route resolution. */
    private static final int FILTER_ORDER = 60;

    /** Logger for service-token audience rejections. */
    private static final Logger LOG = LoggerFactory.getLogger(ServiceAudienceFilter.class);

    /**
     * Validates a service token against the resolved route destination.
     * Overrides must preserve fail-closed handling for unresolved routes.
     * @param exchange current server exchange
     * @param chain remaining gateway filter chain
     * @return completion signal for the request
     */
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        Jwt jwt = exchange.getAttribute(PrivateRouteGuard.ATTR_JWT);
        // Only type: service. A person token carries no aud, and must not (DEC-36).
        if (jwt == null || !PrincipalType.SERVICE.matches(jwt.getClaimAsString("type"))) {
            return chain.filter(exchange);
        }

        Route route = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
        if (route == null) {
            // Should not happen: RoutePredicateHandlerMapping sets it BEFORE the
            // GlobalFilter chain starts. If it does happen, fail closed.
            LOG.error("GATEWAY_ROUTE_ATTR missing at @Order(6) - see PipelineOrderIT");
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

    private Mono<Void> reject(ServerWebExchange exchange, String detail) {
        return ProblemDetails.write(exchange, HttpStatus.FORBIDDEN,
                ErrorTypes.INVALID_AUDIENCE, "Invalid audience", detail);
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
