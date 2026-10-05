package ar.edu.utn.frc.tup.p4.apigateway.loadbalancer;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.VariantProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.cloud.client.discovery.ReactiveDiscoveryClient;
import org.springframework.cloud.gateway.handler.AsyncPredicate;
import org.springframework.cloud.gateway.handler.predicate.AbstractRoutePredicateFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.function.Predicate;

/**
 * Decides whether a request enters the variant lane of a service: exactly one {@code X-Tpi-Variant}
 * line, valid per {@link VariantGrammar}, with at least one usable hint. A hint is usable when it is on
 * the allowlist or, when the allowlist is the lone {@code *}, when an instance of that service declares
 * it. Anything else stays on the stable route, so its breaker, bulkhead, time limit and cookies are
 * those of today. The stock {@code Header} predicate cannot express this: it matches when any one line
 * matches and knows nothing about the allowlist or the instances. Wired only while
 * {@code gateway.variants.enabled=true}.
 */
@Component
@ConditionalOnProperty(prefix = "gateway.variants", name = "enabled", havingValue = "true")
// Javadoc states the conditions of lane entry: trimming it would drop the contract.
@SuppressWarnings("PMD.CommentSize")
public class VariantLaneRoutePredicateFactory
        extends AbstractRoutePredicateFactory<VariantLaneRoutePredicateFactory.Config> {

    /** Name the route definitions use; the factory bean name minus its suffix. */
    public static final String NAME = "VariantLane";

    /** Variant settings: the allowlist and its any-hint mode. */
    private final VariantProperties props;

    /** Discovery, consulted only in the any-hint mode. */
    private final ReactiveDiscoveryClient discovery;

    /**
     * Creates the factory.
     *
     * @param variantProps variant settings, source of the hint allowlist
     * @param discoveryClient discovery client that lists the instances of a service
     */
    public VariantLaneRoutePredicateFactory(VariantProperties variantProps, ReactiveDiscoveryClient discoveryClient) {
        super(Config.class);
        this.props = variantProps;
        this.discovery = discoveryClient;
    }

    /**
     * Names the argument of the predicate definition.
     *
     * @return the single argument, the service the lane belongs to
     */
    @Override
    public List<String> shortcutFieldOrder() {
        return List.of("serviceId");
    }

    /**
     * Not used: the decision may need discovery, so the gateway calls {@link #applyAsync(Config)}.
     *
     * @param config configuration of the route
     * @return never returns
     */
    @Override
    public Predicate<ServerWebExchange> apply(Config config) {
        throw new UnsupportedOperationException("VariantLane is asynchronous: use applyAsync");
    }

    /**
     * Builds the predicate for the lane of one service.
     *
     * @param config configuration naming the service
     * @return predicate that is true when the request carries a usable, well-formed selector
     */
    @Override
    public AsyncPredicate<ServerWebExchange> applyAsync(Config config) {
        return exchange -> {
            List<String> requested = requestedHints(exchange);
            if (requested.isEmpty()) {
                return Mono.just(false);
            }
            if (!props.anyHint()) {
                return Mono.just(requested.stream().anyMatch(props.hints()::contains));
            }
            return discovery.getInstances(config.getServiceId())
                    .any(instance -> InstanceHints.declared(instance).stream().anyMatch(requested::contains));
        };
    }

    /**
     * Reads the selector: exactly one header line that follows the grammar.
     *
     * @param exchange the current exchange
     * @return the hints in order, empty for no header, repeated lines or an invalid line
     */
    private static List<String> requestedHints(ServerWebExchange exchange) {
        List<String> lines = exchange.getRequest().getHeaders().get(VariantServiceInstanceListSupplier.VARIANT_HEADER);
        return lines != null && lines.size() == 1 ? VariantGrammar.parse(lines.get(0)) : List.of();
    }

    /** The service whose instances the any-hint mode consults. */
    public static class Config {

        /** Discovery identifier of the service the lane belongs to. */
        private String serviceId;

        /**
         * Returns the service the lane belongs to.
         *
         * @return the discovery identifier
         */
        public String getServiceId() {
            return serviceId;
        }

        /**
         * Sets the service the lane belongs to.
         *
         * @param service the discovery identifier
         */
        public void setServiceId(String service) {
            this.serviceId = service;
        }
    }
}
