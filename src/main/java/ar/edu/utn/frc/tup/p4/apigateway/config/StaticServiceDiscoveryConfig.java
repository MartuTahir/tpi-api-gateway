package ar.edu.utn.frc.tup.p4.apigateway.config;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.StaticServiceProperties;
import ar.edu.utn.frc.tup.p4.apigateway.loadbalancer.StaticServiceDiscoveryClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.cloud.client.discovery.composite.reactive.ReactiveCompositeDiscoveryClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Lets selected services (today only {@code mcp-service}) be reached at a
 * fixed URL, so they need no Eureka registration in production. It wraps the
 * composite discovery client that the load balancer uses; with no static URL
 * configured the bean is left untouched.
 */
@Configuration
public class StaticServiceDiscoveryConfig {

    /** Logger for the startup summary. */
    private static final Logger LOG = LoggerFactory.getLogger(StaticServiceDiscoveryConfig.class);

    /**
     * Post-processor that wraps the composite reactive discovery client.
     *
     * @param properties static destinations; empty means no wrapping
     * @return the bean post-processor
     */
    @Bean
    public static BeanPostProcessor staticServiceDiscoveryPostProcessor(StaticServiceProperties properties) {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) {
                if (properties.any() && bean instanceof ReactiveCompositeDiscoveryClient composite) {
                    LOG.info("STATIC_SERVICES services={}", properties.urls().keySet());
                    return new StaticServiceDiscoveryClient(composite, properties);
                }
                return bean;
            }
        };
    }
}
