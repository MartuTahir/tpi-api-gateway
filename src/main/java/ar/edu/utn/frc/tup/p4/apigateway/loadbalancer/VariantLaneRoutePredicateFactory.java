package ar.edu.utn.frc.tup.p4.apigateway.loadbalancer;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.VariantProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.cloud.gateway.handler.predicate.AbstractRoutePredicateFactory;
import org.springframework.cloud.gateway.handler.predicate.GatewayPredicate;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;

import java.util.List;
import java.util.function.Predicate;

/**
 * Decides whether a request enters the variant lane: exactly one {@code X-Tpi-Variant} line,
 * valid per {@link VariantGrammar}, with at least one hint on the allowlist. Anything else stays
 * on the stable route, so its breaker, bulkhead, time limit and cookies are those of today.
 * The stock {@code Header} predicate cannot express this: it matches when any one line matches
 * and knows nothing about the allowlist. Wired only while {@code gateway.variants.enabled=true}.
 */
@Component
@ConditionalOnProperty(prefix = "gateway.variants", name = "enabled", havingValue = "true")
// Javadoc states the three conditions of lane entry: trimming it would drop the contract.
@SuppressWarnings("PMD.CommentSize")
public class VariantLaneRoutePredicateFactory
        extends AbstractRoutePredicateFactory<VariantLaneRoutePredicateFactory.Config> {

    /** Name the route definitions use; the factory bean name minus its suffix. */
    public static final String NAME = "VariantLane";

    /** Hints allowed to select an instance. */
    private final List<String> allowedHints;

    /**
     * Creates the factory.
     *
     * @param props variant settings, source of the hint allowlist
     */
    public VariantLaneRoutePredicateFactory(VariantProperties props) {
        super(Config.class);
        this.allowedHints = props.hints();
    }

    /**
     * Builds the predicate. It takes no arguments.
     *
     * @param config empty configuration
     * @return predicate that is true when the request carries an allowlisted, well-formed selector
     */
    @Override
    public Predicate<ServerWebExchange> apply(Config config) {
        return (GatewayPredicate) exchange -> entersLane(exchange);
    }

    /**
     * Tells whether the request carries a selector that may enter the lane.
     *
     * @param exchange the current exchange
     * @return {@code true} for one valid line with at least one allowlisted hint
     */
    private boolean entersLane(ServerWebExchange exchange) {
        List<String> lines = exchange.getRequest().getHeaders().get(VariantServiceInstanceListSupplier.VARIANT_HEADER);
        return lines != null && lines.size() == 1
                && VariantGrammar.parse(lines.get(0)).stream().anyMatch(allowedHints::contains);
    }

    /** No arguments: the rule lives in the factory. */
    public static class Config {
    }
}
