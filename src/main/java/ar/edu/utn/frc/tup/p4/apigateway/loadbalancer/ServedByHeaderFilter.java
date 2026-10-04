package ar.edu.utn.frc.tup.p4.apigateway.loadbalancer;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.loadbalancer.Response;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.filter.ReactiveLoadBalancerClientFilter;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;

import reactor.core.publisher.Mono;

import static org.springframework.cloud.gateway.support.ServerWebExchangeUtils.GATEWAY_LOADBALANCER_RESPONSE_ATTR;

/**
 * Writes the header only for requests that carry a valid X-Tpi-Variant;
 * hint-free traffic is left untouched. Wired only while
 * {@code gateway.variants.enabled=true}.
 *
 * <p>It runs right after {@link ReactiveLoadBalancerClientFilter} and before
 * the routing filter commits the response.
 */
@Component
@ConditionalOnProperty(prefix = "gateway.variants", name = "enabled", havingValue = "true")
@SuppressWarnings("PMD.AtLeastOneConstructor")
public class ServedByHeaderFilter implements GlobalFilter, Ordered {

    /** Response header that reports the chosen instance. */
    public static final String SERVED_BY_HEADER = "X-Tpi-Served-By";

    /**
     * Sets the header from the load-balancer response and continues the chain.
     *
     * @param exchange the current exchange
     * @param chain the rest of the filter chain
     * @return completion of the filtered exchange
     */
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        if (!exchange.getRequest().getHeaders().containsHeader(VariantServiceInstanceListSupplier.VARIANT_HEADER)) {
            return chain.filter(exchange);
        }
        Response<ServiceInstance> response = exchange.getAttribute(GATEWAY_LOADBALANCER_RESPONSE_ATTR);
        if (response != null && response.hasServer()) {
            String instanceId = response.getServer().getInstanceId();
            if (instanceId != null && !instanceId.isBlank()) {
                exchange.getResponse().getHeaders().set(SERVED_BY_HEADER, instanceId);
            }
        }
        return chain.filter(exchange);
    }

    /**
     * Runs immediately after the load-balancer filter.
     *
     * @return the load-balancer filter order plus one
     */
    @Override
    public int getOrder() {
        return ReactiveLoadBalancerClientFilter.LOAD_BALANCER_CLIENT_FILTER_ORDER + 1;
    }

}
