package ar.edu.utn.frc.tup.p4.apigateway.filters;

import ar.edu.utn.frc.tup.p4.apigateway.routing.PublicRouteMatcher;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * Pipeline step 4 - @Order(3).
 *
 * Marks the exchange as public according to the route convention of §5:
 * `/api/{name}/public/**`. The guards below consume it: they need to know
 * whether a token is required WITHOUT each one re-parsing the path.
 */
@Component
public class PublicRouteGuard implements GlobalFilter, Ordered {

    /** Exchange attribute key that marks the current route as public. */
    public static final String ATTR_IS_PUBLIC = "gateway.isPublic";

    /**
     * Matcher that decides whether a route follows the
     * {@code /api/{x}/public/**} convention.
     */
    private final PublicRouteMatcher matcher;

    /** Order of this guard in the global filter chain. */
    private static final int ORDER = 30;

    /**
     * Creates the guard with the public route matcher.
     *
     * @param routeMatcher matcher for public routes
     */
    public PublicRouteGuard(PublicRouteMatcher routeMatcher) {
        this.matcher = routeMatcher;
    }

    /**
     * Marks the exchange as public or private and forwards it down the chain.
     *
     * @param exchange the current server exchange
     * @param chain    the gateway filter chain
     * @return a mono that completes when the request is handled
     */
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        boolean isPublic = matcher.isPublic(exchange.getRequest().getPath().value());
        exchange.getAttributes().put(ATTR_IS_PUBLIC, isPublic);
        return chain.filter(exchange);
    }

    /**
     * The lower order value runs first; 30 places this guard after
     * LoggingFilter (20) and before PrivateRouteGuard (40).
     *
     * @return the filter order
     */
    @Override
    public int getOrder() {
        return ORDER;
    }
}
