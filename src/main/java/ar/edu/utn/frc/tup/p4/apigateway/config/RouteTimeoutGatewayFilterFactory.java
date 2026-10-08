package ar.edu.utn.frc.tup.p4.apigateway.config;

import org.springframework.cloud.gateway.filter.GatewayFilter;
import org.springframework.cloud.gateway.filter.factory.AbstractGatewayFilterFactory;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeoutException;

/** Applies a route-specific deadline inside the route's CircuitBreaker filter. */
@Component
public class RouteTimeoutGatewayFilterFactory extends AbstractGatewayFilterFactory<RouteTimeoutGatewayFilterFactory.Config> {

    public RouteTimeoutGatewayFilterFactory() {
        super(Config.class);
    }

    @Override
    public List<String> shortcutFieldOrder() {
        return List.of("timeout");
    }

    @Override
    public GatewayFilter apply(Config config) {
        return (exchange, chain) -> chain.filter(exchange)
                .timeout(config.getTimeout())
                .onErrorMap(java.util.concurrent.TimeoutException.class,
                        error -> new TimeoutException("Route exceeded timeout of " + config.getTimeout()));
    }

    /** Timeout for the downstream request and response stream. */
    public static class Config {
        private Duration timeout;

        public Duration getTimeout() {
            return timeout;
        }

        public void setTimeout(Duration timeout) {
            this.timeout = timeout;
        }
    }
}
