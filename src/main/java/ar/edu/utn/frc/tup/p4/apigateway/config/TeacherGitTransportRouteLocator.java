package ar.edu.utn.frc.tup.p4.apigateway.config;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.GatewayRoutingProperties;
import ar.edu.utn.frc.tup.p4.apigateway.config.properties.TeacherGitTransportProperties;
import ar.edu.utn.frc.tup.p4.apigateway.routing.TeacherGitRouteMatcher;
import ar.edu.utn.frc.tup.p4.apigateway.routing.TeacherGitRoutes;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/**
 * Publishes stable, allowlist-gated teacher local-Git routes. They bypass the
 * generic route definitions, so no default Retry or CircuitBreaker/3 s
 * time-limiter is attached and no path is rewritten.
 */
@Configuration(proxyBeanMethods = false)
public final class TeacherGitTransportRouteLocator {

    /** Special routes win before variant, assets and ordinary service routes. */
    private static final int TRANSPORT_ORDER = -3;

    /**
     * Publishes the routes only when practical-challenge is allowlisted.
     *
     * @param routing gateway allowlist
     * @param properties teacher transport deadlines
     * @return special routes without route-definition default filters
     */
    @Bean
    RouteLocator teacherGitTransportRoutes(GatewayRoutingProperties routing,
                                           TeacherGitTransportProperties properties) {
        List<Route> routes = new ArrayList<>();
        if (routing.allowlist().contains(TeacherGitRouteMatcher.SERVICE_ID)) {
            routes.add(route(TeacherGitRoutes.GIT_ID, TeacherGitRouteMatcher::isGit,
                    properties.connectTimeout(), properties.gitHeaderTimeout(), TeacherGitRoutes.GIT));
            routes.add(route(TeacherGitRoutes.EXCHANGE_ID, TeacherGitRouteMatcher::isExchange,
                    properties.connectTimeout(), properties.exchangeTimeout(), TeacherGitRoutes.EXCHANGE));
            routes.add(route(TeacherGitRoutes.MANAGEMENT_ID, TeacherGitRouteMatcher::isManagement,
                    properties.connectTimeout(), properties.exchangeTimeout(), TeacherGitRoutes.MANAGEMENT));
        }
        return () -> Flux.fromIterable(routes);
    }

    private Route route(String id, Predicate<ServerWebExchange> predicate,
                        Duration connectTimeout, Duration responseTimeout, String profile) {
        Route.AsyncBuilder builder = Route.async().id(id).order(TRANSPORT_ORDER)
                .predicate(predicate)
                .uri(URI.create("lb://" + TeacherGitRouteMatcher.SERVICE_ID));
        if (profile != null) {
            builder.metadata(TeacherGitRoutes.METADATA_KEY, profile)
                    .metadata("connect-timeout", Math.toIntExact(connectTimeout.toMillis()))
                    .metadata("response-timeout", responseTimeout.toMillis());
        }
        return builder.build();
    }
}
