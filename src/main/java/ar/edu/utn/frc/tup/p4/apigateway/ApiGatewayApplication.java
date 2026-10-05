package ar.edu.utn.frc.tup.p4.apigateway;

import ar.edu.utn.frc.tup.p4.apigateway.loadbalancer.VariantLoadBalancerConfiguration;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;
import org.springframework.cloud.loadbalancer.annotation.LoadBalancerClients;

/**
 * Starts the API gateway and enables its Spring configuration.
 *
 * <p>{@code @LoadBalancerClients} registers the variant load-balancer
 * configuration, whose supplier bean only exists while
 * {@code gateway.variants.enabled=true}.
 */
@SpringBootApplication
@EnableDiscoveryClient
@ConfigurationPropertiesScan
@LoadBalancerClients(defaultConfiguration = VariantLoadBalancerConfiguration.class)
public class ApiGatewayApplication {

    /**
     * Runs the Spring Boot application.
     *
     * @param args command-line arguments passed to Spring Boot
     */
    public static void main(String[] args) {
        SpringApplication.run(ApiGatewayApplication.class, args);
    }
}
