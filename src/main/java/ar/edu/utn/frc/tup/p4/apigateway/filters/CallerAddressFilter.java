package ar.edu.utn.frc.tup.p4.apigateway.filters;

import ar.edu.utn.frc.tup.p4.apigateway.config.AssessmentTransportRouteLocator;
import ar.edu.utn.frc.tup.p4.apigateway.routing.ClientAddressResolver;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * Captures the verified caller address before outbound headers are assembled.
 */
@Component
public final class CallerAddressFilter implements GlobalFilter, Ordered {

    /** Exchange attribute consumed by the final outbound XFF header filter. */
    public static final String CALLER_ADDRESS_ATTRIBUTE = "gateway.verifiedCallerAddress";

    /** Runs after identity validation and before route scoped rate limits. */
    private static final int FILTER_ORDER = 75;

    /** Uses the same trusted proxy configuration as IP rate limiting. */
    private final ClientAddressResolver addressResolver;

    /**
     * Creates the caller address filter.
     *
     * @param clientAddressResolver trusted caller address resolver
     */
    public CallerAddressFilter(ClientAddressResolver clientAddressResolver) {
        this.addressResolver = clientAddressResolver;
    }

    /**
     * Caches the verified caller address for practical-challenge outbound requests.
     *
     * @param exchange current exchange
     * @param chain remaining gateway filter chain
     * @return completion of the downstream filter chain
     */
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        Route route = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
        if (route != null && AssessmentTransportRouteLocator.SERVICE_ID.equals(route.getUri().getHost())) {
            exchange.getAttributes().put(CALLER_ADDRESS_ATTRIBUTE, addressResolver.resolve(exchange));
        }
        return chain.filter(exchange);
    }

    /**
     * Returns the filter's position after identity propagation.
     *
     * @return global filter order
     */
    @Override
    public int getOrder() {
        return FILTER_ORDER;
    }
}
