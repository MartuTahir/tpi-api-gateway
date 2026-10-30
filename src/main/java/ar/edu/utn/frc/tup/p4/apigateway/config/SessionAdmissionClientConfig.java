package ar.edu.utn.frc.tup.p4.apigateway.config;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.client.loadbalancer.LoadBalanced;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.reactive.function.client.WebClient;

/** Private admission client using existing service discovery. */
@Configuration
public class SessionAdmissionClientConfig {
    /** @return load-balanced builder dedicated to the private admission protocol */
    @Bean
    @LoadBalanced
    public WebClient.Builder sessionAdmissionBuilder() {
        return WebClient.builder();
    }

    /**
     * @param builder private discovery-aware HTTP client builder
     * @param baseUrl private Users endpoint (normally resolved through discovery)
     * @return bounded reactive admission client
     */
    @Bean
    public WebClient sessionAdmissionClient(@Qualifier("sessionAdmissionBuilder") WebClient.Builder builder,
            @Value("${gateway.session-admission.base-url:http://users-service}") String baseUrl) {
        return builder.baseUrl(baseUrl).build();
    }
}
