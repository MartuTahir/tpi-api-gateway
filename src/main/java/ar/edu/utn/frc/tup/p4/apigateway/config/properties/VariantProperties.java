package ar.edu.utn.frc.tup.p4.apigateway.config.properties;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * W2 - variant routing settings. Off by default: with the flag off the stock
 * round-robin runs and {@code X-Tpi-Variant} is ignored.
 *
 * @param enabled whether the variant supplier and the variant route lane are wired
 */
@ConfigurationProperties(prefix = "gateway.variants")
public record VariantProperties(boolean enabled) {
}
