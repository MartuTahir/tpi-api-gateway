package ar.edu.utn.frc.tup.p4.apigateway.config.properties;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Services reached at a fixed address instead of through discovery. The route
 * stays {@code lb://<serviceId>}; only the instance lookup changes.
 *
 * @param urls serviceId to http(s) base URL; blank entries are ignored
 */
@ConfigurationProperties(prefix = "gateway.static-services")
public record StaticServiceProperties(Map<String, String> urls) {

    /** Validates every URL at startup: a typo must not fall back to discovery. */
    public StaticServiceProperties {
        Map<String, String> clean = new LinkedHashMap<>();
        if (urls != null) {
            urls.forEach((serviceId, url) -> {
                if (url != null && !url.isBlank()) {
                    clean.put(serviceId.toLowerCase(Locale.ROOT), validated(serviceId, url.trim()));
                }
            });
        }
        urls = Map.copyOf(clean);
    }

    private static String validated(String serviceId, String url) {
        URI uri = URI.create(url);
        String scheme = uri.getScheme();
        boolean httpScheme = "http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme);
        if (!httpScheme || uri.getHost() == null) {
            throw new IllegalArgumentException("Static URL of '" + serviceId
                    + "' must be an absolute http(s) URL with a host");
        }
        return url;
    }

    /** @return whether at least one destination has a fixed address */
    public boolean any() {
        return !urls.isEmpty();
    }
}
