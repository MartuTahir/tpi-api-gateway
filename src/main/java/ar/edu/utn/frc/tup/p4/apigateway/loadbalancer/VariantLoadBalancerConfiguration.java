package ar.edu.utn.frc.tup.p4.apigateway.loadbalancer;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.cloud.loadbalancer.core.ServiceInstanceListSupplier;
import org.springframework.cloud.loadbalancer.core.ServiceInstanceListSupplierBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * Load-balancer configuration that plugs the variant-aware filter into the
 * stock supplier chain; it is registered through {@code @LoadBalancerClients}
 * and its bean only exists while {@code gateway.variants.enabled=true}.
 * Not a {@code @Configuration}: it lives in the per-client child context
 * and must not be reached by the component scan.
 */
@SuppressWarnings("PMD.AtLeastOneConstructor")
public class VariantLoadBalancerConfiguration {

    /** Delegate creator that appends the variant filter to the chain. */
    private static final ServiceInstanceListSupplierBuilder.DelegateCreator VARIANT_FILTER = (context,
            delegate) -> new VariantServiceInstanceListSupplier(delegate);

    /**
     * Builds the discovery and caching chain with the variant filter on top.
     *
     * @param context per-service load-balancer child context
     * @return the supplier used to choose instances
     */
    @Bean
    @Primary
    @ConditionalOnProperty(prefix = "gateway.variants", name = "enabled", havingValue = "true")
    public ServiceInstanceListSupplier variantServiceInstanceListSupplier(ConfigurableApplicationContext context) {
        return ServiceInstanceListSupplier.builder()
                .withDiscoveryClient()
                .withCaching()
                .with(VARIANT_FILTER)
                .build(context);
    }

}
