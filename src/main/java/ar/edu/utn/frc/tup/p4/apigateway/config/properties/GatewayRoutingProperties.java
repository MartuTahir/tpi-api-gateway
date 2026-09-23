package ar.edu.utn.frc.tup.p4.apigateway.config.properties;

import jakarta.validation.constraints.NotEmpty;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.util.List;
import java.util.Locale;

// The derivation from the spec in one place, and only in one direction: the
// inverse (segment -> serviceId) is not here and must not be. Rebuilding it
// would force the assumption that every serviceId ends in "-service"; a team
// registering as plain "cursos" breaks the round trip with nothing warning.
// The resolved destination is read from the route's host, which is the exact
// serviceId of the allowlist (ServiceAudienceFilter).
@Validated
@ConfigurationProperties(prefix = "gateway.routing")
public record GatewayRoutingProperties(@NotEmpty List<String> allowlist,
                                       String serviceIdSuffix,
                                       String pathPrefix) {

    /**
     * Converts a service identifier into its public path segment.
     * The reverse conversion is intentionally unsupported because not every
     * identifier must end with the configured service suffix.
     *
     * @param serviceId service identifier from discovery
     * @return normalized public path segment
     */
    public String serviceIdToPathSegment(String serviceId) {
        return serviceId.toLowerCase(Locale.ROOT).replace(serviceIdSuffix, "");
    }
}
