package ar.edu.utn.frc.tup.p4.apigateway.config;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.GatewayRoutingProperties;
import ar.edu.utn.frc.tup.p4.apigateway.config.properties.ResilienceProperties;
import ar.edu.utn.frc.tup.p4.apigateway.config.properties.VariantProperties;
import ar.edu.utn.frc.tup.p4.apigateway.loadbalancer.VariantLaneRoutePredicateFactory;
import ar.edu.utn.frc.tup.p4.apigateway.loadbalancer.VariantLanes;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cloud.gateway.filter.FilterDefinition;
import org.springframework.cloud.gateway.handler.predicate.PredicateDefinition;
import org.springframework.cloud.gateway.route.RouteDefinition;
import org.springframework.cloud.gateway.route.RouteDefinitionLocator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import reactor.core.publisher.Flux;

import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Creates gateway routes from the typed service allowlist in
 * {@link GatewayRoutingProperties}. Routes preserve the original path and
 * use load-balanced URIs, so unavailable services reach the fallback.
 *
 * <p>W2: with the variant flag on, each service also gets a variant-lane
 * route with its own circuit breaker; the stable route is untouched.
 */
@Configuration
public class AllowlistRouteLocator {

    /** Suffix of the variant-lane route, one per allowlisted service. */
    static final String VARIANT_ROUTE_SUFFIX = "-variant";

    /** Suffix of the variant-lane circuit-breaker name. */
    static final String VARIANT_BREAKER_SUFFIX = ".variant";

    /** Ordinary circuit breaker identity for users-service destinations. */
    static final String USERS_SERVICE_BREAKER = "users-service";

    /** Isolated breaker for anonymous public asset downloads. */
    static final String USERS_ASSETS_BREAKER = "users-service-assets";

    /** Destination that owns the chat WebSocket route. */
    static final String NOTIFICATIONS_SERVICE = "notifications-service";

    /** Suffix of the dedicated chat WebSocket route. */
    static final String WS_ROUTE_SUFFIX = "-chat-ws";

    /** Suffix of the dedicated chat WebSocket circuit-breaker name. */
    static final String WS_BREAKER_SUFFIX = ".ws";

    /** Bulkhead lane of the dedicated chat WebSocket route. */
    public static final String WS_LANE = "ws";

    /** Path after the service segment of the chat WebSocket. */
    private static final String CHAT_WS_PATH = "/chat/ws";

    /** Prefix of every route id this locator generates. */
    private static final String ROUTE_ID_PREFIX = "allowlist-";

    /** Load-balanced URI scheme, resolved against service discovery. */
    private static final String LB_SCHEME = "lb://";

    /**
     * The variant lane must be evaluated BEFORE the stable route: both match
     * Path, and the first matching route wins, so a stable route would catch
     * every request carrying a hint. Lower order = higher precedence; the
     * stable route keeps its default (0), so its definition is identical with
     * the flag on and off.
     */
    private static final int VARIANT_ROUTE_ORDER = -1;

    /** Assets are evaluated before both the variant and stable users routes. */
    private static final int ASSETS_ROUTE_ORDER = -2;

    /** The chat WebSocket wins over the assets, variant and stable routes. */
    private static final int WS_ROUTE_ORDER = -3;

    /** Gateway routing and allowlist settings. */
    private final GatewayRoutingProperties props;

    /** Response-header deadline for ordinary routes. */
    private final Duration defaultTimeout;

    /** Response-header deadline for the public assets route. */
    private final Duration assetsTimeout;

    /** Response-header deadline for variant routes. */
    private final Duration laneTimeout;

    /** Whether the variant route lane is generated. */
    private final boolean variantsEnabled;

    /** Whether the dedicated chat WebSocket route is generated. */
    private final boolean wsRouteEnabled;

    /** Services that never get a variant lane. */
    private final Set<String> excludedServices;

    /**
     * Creates a route locator with the variant lane disabled. Kept for callers
     * that build the locator by hand; Spring uses the configured constructor.
     *
     * @param routingProperties gateway routing and allowlist settings
     */
    public AllowlistRouteLocator(GatewayRoutingProperties routingProperties) {
        this(routingProperties, new VariantProperties(false), ResilienceProperties.DEFAULT_TIME_LIMITER_TIMEOUT,
                ResilienceProperties.DEFAULT_ASSETS_TIMEOUT, false);
    }

    /**
     * Creates a route locator backed by the configured allowlist.
     *
     * @param routingProperties gateway routing and allowlist settings
     * @param variantProperties W2 variant-routing settings
     */
    public AllowlistRouteLocator(GatewayRoutingProperties routingProperties, VariantProperties variantProperties) {
        this(routingProperties, variantProperties, ResilienceProperties.DEFAULT_TIME_LIMITER_TIMEOUT,
                ResilienceProperties.DEFAULT_ASSETS_TIMEOUT, false);
    }

    /**
     * Creates a route locator using configured resilience deadlines.
     *
     * @param routingProperties gateway routing and allowlist settings
     * @param variantProperties variant-routing settings
     * @param resilienceProperties resilience deadlines
     */
    @Autowired
    public AllowlistRouteLocator(GatewayRoutingProperties routingProperties, VariantProperties variantProperties,
                                 ResilienceProperties resilienceProperties) {
        this(routingProperties, variantProperties, resilienceProperties.timeLimiterTimeout(),
                resilienceProperties.assetsTimeout(), resilienceProperties.wsRouteEnabled());
    }

    private AllowlistRouteLocator(GatewayRoutingProperties routingProperties, VariantProperties variantProperties,
                                  Duration defaultTimeoutValue, Duration assetsTimeoutValue, boolean wsEnabled) {
        this.props = routingProperties;
        this.defaultTimeout = defaultTimeoutValue;
        this.assetsTimeout = assetsTimeoutValue;
        this.laneTimeout = variantProperties.laneTimeout();
        this.variantsEnabled = variantProperties.enabled();
        this.wsRouteEnabled = wsEnabled;
        this.excludedServices = Set.copyOf(variantProperties.excludedServices());
    }

    /**
     * Bean that Spring Cloud Gateway consumes to build the route table.
     * It returns a {@code Flux} of definitions: one stable route per serviceId
     * in the allowlist, plus one variant-lane route per serviceId while the
     * variant flag is on.
     *
     * @return locator that publishes the allowlisted route definitions
     */
    @Bean
    public RouteDefinitionLocator allowlistRouteDefinitions() {
        List<RouteDefinition> definitions = props.allowlist().stream()
                .flatMap(this::routesFor)
                .toList();
        return () -> Flux.fromIterable(definitions);
    }

    /**
     * Returns the definitions for one service: the chat WebSocket first (when
     * enabled), then the variant lane (when enabled) and then the stable route.
     *
     * @param serviceId discovery identifier of the destination service
     * @return the route definitions for that service
     */
    private Stream<RouteDefinition> routesFor(String serviceId) {
        RouteDefinition stable = routeFor(serviceId);
        Stream<RouteDefinition> routes;
        if (!variantsEnabled || excludedServices.contains(serviceId)) {
            routes = isUsersService(serviceId) ? Stream.of(assetsRouteFor(serviceId), stable) : Stream.of(stable);
        } else {
            routes = isUsersService(serviceId)
                    ? Stream.of(assetsRouteFor(serviceId), variantRouteFor(serviceId), stable)
                    : Stream.of(variantRouteFor(serviceId), stable);
        }
        return wsRouteEnabled && isNotificationsService(serviceId)
                ? Stream.concat(Stream.of(webSocketRouteFor(serviceId)), routes)
                : routes;
    }

    /**
     * users-service -> route {@code id=allowlist-users-service},
     * {@code uri=lb://users-service}, {@code Path=/api/users/**}, path NOT
     * rewritten (R7), own CircuitBreaker named after the serviceId.
     *
     * @param serviceId discovery identifier of the destination service
     * @return route definition for the allowlisted service
     */
    @SuppressWarnings("PMD.UnusedPrivateMethod")
    private RouteDefinition routeFor(String serviceId) {
        RouteDefinition def = new RouteDefinition();
        def.setId(ROUTE_ID_PREFIX + serviceId);
        def.setUri(URI.create(LB_SCHEME + serviceId));
        def.setPredicates(List.of(pathPredicate(serviceId)));
        def.setFilters(isUsersService(serviceId)
                ? List.of(circuitBreakerFor(serviceId, true), routeTimeout(defaultTimeout))
                : List.of(circuitBreakerFor(serviceId, true)));
        return def;
    }

    /**
     * Dedicated anonymous assets route, ordered before the general users route.
     * It uses an isolated assets breaker and carries its own response-header
     * timeout.
     *
     * @param serviceId discovery identifier of the destination service
     * @return route definition for public assets
     */
    private RouteDefinition assetsRouteFor(String serviceId) {
        RouteDefinition def = new RouteDefinition();
        def.setId(ROUTE_ID_PREFIX + serviceId + "-public-assets");
        def.setUri(URI.create(LB_SCHEME + serviceId));
        def.setOrder(ASSETS_ROUTE_ORDER);
        def.setPredicates(List.of(new PredicateDefinition("Path=" + props.pathPrefix() + "/"
                + props.serviceIdToPathSegment(serviceId) + "/public/assets/**")));
        def.setFilters(List.of(circuitBreakerFor(USERS_ASSETS_BREAKER, true), routeTimeout(assetsTimeout)));
        return def;
    }

    /**
     * Dedicated long-lived chat WebSocket route, ordered before every other
     * notifications route. It keeps every global filter (session, identity,
     * rate limit) and carries its own breaker and bulkhead lane.
     *
     * @param serviceId discovery identifier of the destination service
     * @return route definition for the chat WebSocket
     */
    private RouteDefinition webSocketRouteFor(String serviceId) {
        RouteDefinition def = new RouteDefinition();
        def.setId(ROUTE_ID_PREFIX + serviceId + WS_ROUTE_SUFFIX);
        def.setUri(URI.create(LB_SCHEME + serviceId));
        def.setOrder(WS_ROUTE_ORDER);
        def.setPredicates(List.of(new PredicateDefinition("Path=" + props.pathPrefix() + "/"
                + props.serviceIdToPathSegment(serviceId) + CHAT_WS_PATH)));
        def.setFilters(List.of(circuitBreakerFor(serviceId + WS_BREAKER_SUFFIX, true)));
        // The bulkhead reads the lane from the route metadata and appends it to
        // the destination key: sockets get notifications-service.ws, not the
        // notifications-service permits that the REST routes use.
        def.setMetadata(Map.of(VariantLanes.METADATA_KEY, WS_LANE));
        return def;
    }

    private boolean isUsersService(String serviceId) {
        return USERS_SERVICE_BREAKER.equals(serviceId);
    }

    private boolean isNotificationsService(String serviceId) {
        return NOTIFICATIONS_SERVICE.equals(serviceId);
    }

    private FilterDefinition routeTimeout(Duration timeout) {
        FilterDefinition filter = new FilterDefinition("RouteTimeout");
        filter.setArgs(Map.of("timeout", timeout.toString()));
        return filter;
    }

    /**
     * Same destination and path as the stable route, entered only by requests
     * with a usable {@code X-Tpi-Variant} selector, with its own breaker.
     *
     * @param serviceId discovery identifier of the destination service
     * @return route definition for the variant lane of the service
     */
    private RouteDefinition variantRouteFor(String serviceId) {
        RouteDefinition def = new RouteDefinition();
        def.setId(ROUTE_ID_PREFIX + serviceId + VARIANT_ROUTE_SUFFIX);
        def.setUri(URI.create(LB_SCHEME + serviceId));
        def.setOrder(VARIANT_ROUTE_ORDER);
        def.setPredicates(List.of(pathPredicate(serviceId), variantLanePredicate(serviceId)));
        def.setFilters(List.of(circuitBreakerFor(serviceId + VARIANT_BREAKER_SUFFIX, false),
                routeTimeout(laneTimeout)));
        def.setMetadata(Map.of(VariantLanes.METADATA_KEY, VariantLanes.VARIANT));
        return def;
    }

    /**
     * Builds the path predicate shared by both lanes.
     *
     * @param serviceId discovery identifier of the destination service
     * @return the Path predicate definition
     */
    private PredicateDefinition pathPredicate(String serviceId) {
        return new PredicateDefinition(
                "Path=" + props.pathPrefix() + "/" + props.serviceIdToPathSegment(serviceId) + "/**");
    }

    /**
     * Builds the predicate that gates the variant lane: one valid selector
     * line with a usable hint ({@link VariantLaneRoutePredicateFactory}).
     *
     * @param serviceId discovery identifier of the service the lane belongs to
     * @return the VariantLane predicate definition
     */
    private PredicateDefinition variantLanePredicate(String serviceId) {
        PredicateDefinition lane = new PredicateDefinition();
        lane.setName(VariantLaneRoutePredicateFactory.NAME);
        lane.setArgs(Map.of("serviceId", serviceId));
        return lane;
    }

    // Per-route filters and default-filters are indexed independently: SCG's
    // RouteDefinitionRouteLocator.loadGatewayFilters() assigns each list its
    // own order starting at 1, so this CircuitBreaker (index 0 -> order 1)
    // and the default Retry (also order 1) land EQUAL. getFilters() adds the
    // default-filters list first, then this route's filters, and its final
    // AnnotationAwareOrderComparator.sort() is a stable sort (java.util
    // TimSort) -- so equal orders keep insertion order. Retry stays first
    // (outer), this breaker second (inner), matching application.yml's
    // documented chain. Verified by decompiling
    // spring-cloud-gateway-server-webflux 5.0.3's RouteDefinitionRouteLocator.
    /**
     * Builds this route's own CircuitBreaker filter definition.
     * @param breakerName circuit-breaker name: the serviceId for the stable
     *                    lane, the serviceId plus a suffix for the variant lane
     * @param convertStatusCodes whether a 5xx answer counts as a breaker failure
     *                           (stable lane only)
     * @return filter definition wired to the shared fallback
     */
    private FilterDefinition circuitBreakerFor(String breakerName, boolean convertStatusCodes) {
        FilterDefinition breaker = new FilterDefinition("CircuitBreaker");
        Map<String, String> args = new LinkedHashMap<>();
        args.put("name", breakerName);
        args.put("fallbackUri", "forward:/fallback/servicio");
        if (convertStatusCodes) {
            args.put("statusCodes", "500,502,503,504");
        }
        breaker.setArgs(args);
        return breaker;
    }
}
