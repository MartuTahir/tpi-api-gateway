package ar.edu.utn.frc.tup.p4.apigateway.config;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.GatewayRoutingProperties;
import ar.edu.utn.frc.tup.p4.apigateway.config.properties.VariantProperties;
import ar.edu.utn.frc.tup.p4.apigateway.loadbalancer.VariantGrammar;
import ar.edu.utn.frc.tup.p4.apigateway.loadbalancer.VariantLanes;
import ar.edu.utn.frc.tup.p4.apigateway.loadbalancer.VariantServiceInstanceListSupplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cloud.gateway.filter.FilterDefinition;
import org.springframework.cloud.gateway.handler.predicate.PredicateDefinition;
import org.springframework.cloud.gateway.route.RouteDefinition;
import org.springframework.cloud.gateway.route.RouteDefinitionLocator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import reactor.core.publisher.Flux;

import java.net.URI;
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

    /**
     * The variant lane must be evaluated BEFORE the stable route: both match
     * Path, and the first matching route wins, so a stable route would catch
     * every request carrying a hint. Lower order = higher precedence; the
     * stable route keeps its default (0), so its definition is identical with
     * the flag on and off.
     */
    private static final int VARIANT_ROUTE_ORDER = -1;

    /**
     * Regex a header value must match to enter the variant lane: the single
     * grammar of {@code X-Tpi-Variant}. Anything else stays on the stable route.
     */
    static final String VARIANT_HINT_PATTERN = VariantGrammar.LIST_PATTERN;

    /** Gateway routing and allowlist settings. */
    private final GatewayRoutingProperties props;

    /** Whether the variant route lane is generated. */
    private final boolean variantsEnabled;

    /** Services that never get a variant lane. */
    private final Set<String> excludedServices;

    /**
     * Creates a route locator with the variant lane disabled. Kept for callers
     * that build the locator by hand; Spring uses the two-argument constructor.
     *
     * @param routingProperties gateway routing and allowlist settings
     */
    public AllowlistRouteLocator(GatewayRoutingProperties routingProperties) {
        this(routingProperties, new VariantProperties(false));
    }

    /**
     * Creates a route locator backed by the configured allowlist.
     *
     * @param routingProperties gateway routing and allowlist settings
     * @param variantProperties W2 variant-routing settings
     */
    @Autowired
    public AllowlistRouteLocator(GatewayRoutingProperties routingProperties, VariantProperties variantProperties) {
        this.props = routingProperties;
        this.variantsEnabled = variantProperties.enabled();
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
     * Returns the definitions for one service: the variant lane first (when
     * enabled) and then the stable route.
     *
     * @param serviceId discovery identifier of the destination service
     * @return the route definitions for that service
     */
    private Stream<RouteDefinition> routesFor(String serviceId) {
        RouteDefinition stable = routeFor(serviceId);
        if (!variantsEnabled || excludedServices.contains(serviceId)) {
            return Stream.of(stable);
        }
        return Stream.of(variantRouteFor(serviceId), stable);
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
        def.setId("allowlist-" + serviceId);
        def.setUri(URI.create("lb://" + serviceId));
        def.setPredicates(List.of(pathPredicate(serviceId)));
        def.setFilters(List.of(circuitBreakerFor(serviceId, true)));
        return def;
    }

    /**
     * Same destination and path as the stable route, entered only by requests
     * carrying a hint-looking {@code X-Tpi-Variant}, with its own breaker.
     *
     * @param serviceId discovery identifier of the destination service
     * @return route definition for the variant lane of the service
     */
    private RouteDefinition variantRouteFor(String serviceId) {
        RouteDefinition def = new RouteDefinition();
        def.setId("allowlist-" + serviceId + VARIANT_ROUTE_SUFFIX);
        def.setUri(URI.create("lb://" + serviceId));
        def.setOrder(VARIANT_ROUTE_ORDER);
        def.setPredicates(List.of(pathPredicate(serviceId), variantHeaderPredicate()));
        def.setFilters(List.of(circuitBreakerFor(serviceId + VARIANT_BREAKER_SUFFIX, false)));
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
     * Builds the header predicate that gates the variant lane. Uses named args
     * instead of the {@code Header=<name>,<regex>} shortcut: the shortcut splits
     * its text on commas and the hint regex contains one.
     *
     * @return the Header predicate definition
     */
    private PredicateDefinition variantHeaderPredicate() {
        PredicateDefinition header = new PredicateDefinition();
        header.setName("Header");
        header.setArgs(Map.of("header", VariantServiceInstanceListSupplier.VARIANT_HEADER,
                "regexp", VARIANT_HINT_PATTERN));
        return header;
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
