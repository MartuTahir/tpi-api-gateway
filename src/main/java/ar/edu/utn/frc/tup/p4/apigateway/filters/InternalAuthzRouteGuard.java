package ar.edu.utn.frc.tup.p4.apigateway.filters;

import ar.edu.utn.frc.tup.p4.apigateway.constants.ErrorTypes;
import ar.edu.utn.frc.tup.p4.apigateway.constants.PrincipalType;
import ar.edu.utn.frc.tup.p4.apigateway.security.PrincipalContext;
import ar.edu.utn.frc.tup.p4.apigateway.web.ProblemDetails;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/** Restricts the internal Users permissions route to its scoped service caller. */
@Component
// Stateless component with no dependencies to inject.
@SuppressWarnings("PMD.AtLeastOneConstructor")
public final class InternalAuthzRouteGuard implements GlobalFilter, Ordered {

    /** The only route prefix which accepts the internal permissions scope. */
    private static final String ROUTE_PATTERN = "/api/users/internal/authz/**";
    /** Scope Users requires for effective permissions reads. */
    private static final String REQUIRED_SCOPE = "users.authz.read";
    /** Path matcher for the private Users endpoint. */
    private static final AntPathMatcher MATCHER = new AntPathMatcher();
    /** Runs after audience validation and before organization routing checks. */
    private static final int ORDER = 61;

    /**
     * Allows only a service token with the Users permissions-read scope.
     *
     * @param exchange current routed request
     * @param chain remaining gateway filters
     * @return downstream result or a problem-details rejection
     */
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        String path = exchange.getRequest().getPath().value();
        if (!MATCHER.match(ROUTE_PATTERN, path)) {
            return chain.filter(exchange);
        }

        Jwt jwt = exchange.getAttribute(PrivateRouteGuard.ATTR_JWT);
        boolean permitted = jwt != null
                && PrincipalType.SERVICE.matches(jwt.getClaimAsString("type"))
                && PrincipalContext.from(jwt).scopes().contains(REQUIRED_SCOPE);
        if (permitted) {
            return chain.filter(exchange);
        }

        return ProblemDetails.write(exchange, HttpStatus.FORBIDDEN, ErrorTypes.ACCESS_DENIED,
                "Acceso denegado", "El token de servicio no tiene el alcance requerido.");
    }

    /**
     * Returns the order after destination audience validation.
     *
     * @return filter order
     */
    @Override
    public int getOrder() {
        return ORDER;
    }
}
