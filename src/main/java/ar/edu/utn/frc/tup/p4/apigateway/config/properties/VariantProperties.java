package ar.edu.utn.frc.tup.p4.apigateway.config.properties;

import ar.edu.utn.frc.tup.p4.apigateway.loadbalancer.VariantGrammar;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

import java.time.Duration;
import java.util.List;

/**
 * Variant routing settings. Off by default: with the flag off the stock
 * round-robin runs and {@code X-Tpi-Variant} is ignored.
 *
 * @param enabled whether the variant supplier and the variant route lane are wired
 * @param laneTimeout time limit of the variant lane breakers, longer than the stable one so a
 *                    developer can debug a variant
 * @param hints the hints that are allowed to select an instance; an instance declaring only other
 *              hints is ignored
 * @param excludedServices services that never get a variant lane (their hinted requests go stable)
 */
// Four components need four @param tags; the 6-line Javadoc cap cannot fit them.
@SuppressWarnings("PMD.CommentSize")
@ConfigurationProperties(prefix = "gateway.variants")
public record VariantProperties(boolean enabled,
                                Duration laneTimeout,
                                List<String> hints,
                                List<String> excludedServices) {

    /**
     * Default time limit of the variant lane: above the production gateway timeout (25 s),
     * below nginx's 30 s read timeout.
     */
    private static final Duration DEFAULT_LANE_TIMEOUT = Duration.ofSeconds(28);

    /** Services that never get a variant lane unless the property says otherwise. */
    private static final List<String> DEFAULT_EXCLUDED = List.of("users-service");

    /**
     * Applies the defaults and, with the flag on, validates every allowed hint against the grammar
     * (a typo in the allowlist of a gateway whose feature is off must not stop it).
     *
     * @param enabled whether the variant lane is wired
     * @param laneTimeout lane time limit, {@code null} for the default
     * @param hints allowed hints, {@code null} for none
     * @param excludedServices excluded services, {@code null} for the default
     */
    @ConstructorBinding
    @SuppressWarnings("PMD.UnusedAssignment")   // false positive: PMD misses the implicit field assignment of a compact constructor
    public VariantProperties {
        laneTimeout = laneTimeout == null ? DEFAULT_LANE_TIMEOUT : laneTimeout;
        hints = hints == null ? List.of() : List.copyOf(hints);
        excludedServices = excludedServices == null ? DEFAULT_EXCLUDED : List.copyOf(excludedServices);
        if (enabled) {
            for (String hint : hints) {
                if (!VariantGrammar.isValidHint(hint)) {
                    throw new IllegalArgumentException("gateway.variants.hints contains an invalid hint: " + hint);
                }
            }
        }
    }

    /**
     * Creates the settings with every default, for callers that only care about the flag.
     *
     * @param variantsEnabled whether the variant lane is wired
     */
    public VariantProperties(boolean variantsEnabled) {
        this(variantsEnabled, null, null, null);
    }
}
