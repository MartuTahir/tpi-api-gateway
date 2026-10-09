package ar.edu.utn.frc.tup.p4.apigateway.config;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.AssessmentTransportProperties;
import ar.edu.utn.frc.tup.p4.apigateway.config.properties.GatewayRoutingProperties;
import ar.edu.utn.frc.tup.p4.apigateway.routing.AssessmentTransportRoutes;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;

/**
 * Builds stable, allowlist-gated routes that bypass route-definition defaults.
 */
@Configuration(proxyBeanMethods = false)
public final class AssessmentTransportRouteLocator {

    /** This service id is fixed by the practical-challenge integration contract. */
    public static final String SERVICE_ID = "practical-challenge-service";

    /** Special routes must win before variant, assets and ordinary service routes. */
    private static final int TRANSPORT_ORDER = -3;

    /**
     * Same segment-decoding matcher as the generic route predicates, so an
     * encoded path such as {@code %67it} cannot dodge the transfer routes.
     */
    private static final PathPatternParser PATH_PARSER = PathPatternParser.defaultInstance;

    /**
     * Publishes assessment transport routes only when their service is
     * allowlisted.
     *
     * @param routing gateway allowlist
     * @param properties transport settings
     * @return special routes without route-definition default filters
     */
    @Bean
    RouteLocator assessmentTransportRoutes(GatewayRoutingProperties routing,
                                           AssessmentTransportProperties properties) {
        List<Route> routes = new ArrayList<>();
        if (routing.allowlist().contains(SERVICE_ID)) {
            routes.add(route(AssessmentTransportRoutes.GIT_ID, AssessmentTransportRoutes.GIT_PATH,
                    AssessmentTransportRoutes.GIT, properties.gitConnectTimeout(),
                    properties.gitHeaderTimeout()));
            if (!properties.ssePath().isBlank()) {
                routes.add(route(AssessmentTransportRoutes.SSE_ID, properties.ssePath(),
                        AssessmentTransportRoutes.SSE, properties.sseConnectTimeout(),
                        properties.sseHeaderTimeout()));
            }
        }
        return () -> Flux.fromIterable(routes);
    }

    private Route route(String id, String path, String profile,
                        java.time.Duration connectTimeout, java.time.Duration responseTimeout) {
        return Route.async().id(id).order(TRANSPORT_ORDER)
                .predicate(exchange -> matches(path, exchange))
                .uri(URI.create("lb://" + SERVICE_ID))
                .metadata(AssessmentTransportRoutes.METADATA_KEY, profile)
                .metadata("connect-timeout", Math.toIntExact(connectTimeout.toMillis()))
                .metadata("response-timeout", responseTimeout.toMillis())
                .build();
    }

    private boolean matches(String path, ServerWebExchange exchange) {
        PathPattern pattern = PATH_PARSER.parse(path);
        return pattern.matches(exchange.getRequest().getPath().pathWithinApplication());
    }
}
