package ar.edu.utn.frc.tup.p4.apigateway.config;

import org.springframework.cloud.gateway.filter.GatewayFilter;
import org.springframework.cloud.gateway.filter.factory.AbstractGatewayFilterFactory;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;

/** Applies a route-specific deadline through response headers. */
@Component
public final class RouteTimeoutGatewayFilterFactory
        extends AbstractGatewayFilterFactory<RouteTimeoutGatewayFilterFactory.Config> {

    /** Creates the route timeout filter factory. */
    public RouteTimeoutGatewayFilterFactory() {
        super(Config.class);
    }

    /**
     * Returns the shortcut argument order.
     *
     * @return the timeout argument name
     */
    @Override
    public List<String> shortcutFieldOrder() {
        return List.of("timeout");
    }

    /**
     * Applies a timeout to route completion through response headers.
     *
     * @param config timeout configuration
     * @return the route filter
     */
    @Override
    public GatewayFilter apply(Config config) {
        return (exchange, chain) -> chain.filter(exchange)
                .timeout(config.getTimeout());
    }

    /** Timeout through response headers; it does not bound body streaming. */
    public static final class Config {
        /** Configured route timeout. */
        private Duration timeout;

        /**
         * Returns the configured route timeout.
         *
         * @return the timeout
         */
        public Duration getTimeout() {
            return timeout;
        }

        /**
         * Sets the configured route timeout.
         *
         * @param timeoutValue the timeout
         */
        public void setTimeout(Duration timeoutValue) {
            this.timeout = timeoutValue;
        }
    }
}
