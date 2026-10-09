package ar.edu.utn.frc.tup.p4.apigateway.routing;

import ar.edu.utn.frc.tup.p4.apigateway.config.AssessmentTransportRouteLocator;
import ar.edu.utn.frc.tup.p4.apigateway.filters.CallerAddressFilter;
import org.springframework.cloud.gateway.filter.headers.HttpHeadersFilter;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;

/**
 * Replaces outbound XFF after framework header filters on practical-challenge
 * routes.
 */
@Component
public final class CallerAddressHeadersFilter implements HttpHeadersFilter, Ordered {

    /** Resolves the address if a route was invoked without the capture filter. */
    private final ClientAddressResolver addressResolver;

    /**
     * Creates the final outbound caller header filter.
     *
     * @param clientAddressResolver trusted caller address resolver
     */
    public CallerAddressHeadersFilter(ClientAddressResolver clientAddressResolver) {
        this.addressResolver = clientAddressResolver;
    }

    /**
     * Replaces forwarding history with one verified caller address.
     *
     * @param input headers produced by preceding gateway header filters
     * @param exchange current exchange and resolved route
     * @return outbound request headers
     */
    @Override
    public HttpHeaders filter(HttpHeaders input, ServerWebExchange exchange) {
        Route route = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
        if (route == null || !AssessmentTransportRouteLocator.SERVICE_ID.equals(route.getUri().getHost())) {
            return input;
        }
        Object captured = exchange.getAttribute(CallerAddressFilter.CALLER_ADDRESS_ATTRIBUTE);
        String address = captured instanceof String value ? value : addressResolver.resolve(exchange);
        HttpHeaders result = new HttpHeaders();
        result.putAll(input);
        result.set("X-Forwarded-For", address);
        return result;
    }

    /**
     * Runs after the framework forwarding header filters.
     *
     * @return the last header-filter order
     */
    @Override
    public int getOrder() {
        return LOWEST_PRECEDENCE;
    }
}
