package ar.edu.utn.frc.tup.p4.apigateway.config.properties;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Service access matrix keyed by organization id, with a configurable
 * default for organizations without an entry. The gateway knows no
 * organization in particular.
 *
 * @param enabledServices organization id (UUID) to enabled service segments
 * @param defaultEnabledServices defaults for unlisted orgs; empty means closed
 */
@ConfigurationProperties(prefix = "gateway.organizations")
public record OrganizationProperties(Map<String, List<String>> enabledServices,
                                      List<String> defaultEnabledServices) {

    /** Wildcard enabling every allowlisted service segment for an organization. */
    public static final String ALL_SERVICES = "*";

    /**
     * Normalizes organization ids and service segments. A null default leaves unlisted
     * organizations closed.
     *
     * @param enabledServices organization id (UUID) to enabled service segments
     * @param defaultEnabledServices default segments for unlisted organizations
     * @throws IllegalStateException when an organization key is not a canonical UUID
     */
    @SuppressWarnings("PMD.UnusedAssignment")
    public OrganizationProperties {
        Map<String, List<String>> normalized = new TreeMap<>();
        if (enabledServices != null) {
            enabledServices.forEach((organization, segments) -> {
                if (organization != null && segments != null) {
                    normalized.put(requireUuid(organization), normalizeSegments(segments));
                }
            });
        }
        enabledServices = Collections.unmodifiableMap(normalized);
        defaultEnabledServices = defaultEnabledServices == null
                ? List.of() : normalizeSegments(defaultEnabledServices);
    }

    private static String requireUuid(String organization) {
        String key = organization.trim().toLowerCase(Locale.ROOT);
        if (!isCanonicalUuid(key)) {
            throw new IllegalStateException("gateway.organizations.enabled-services keys must be "
                    + "organization UUIDs in canonical form: '" + organization.trim() + "'");
        }
        return key;
    }

    /**
     * Accepts only the canonical 8-4-4-4-12 form: {@link UUID#fromString}
     * also parses short forms such as {@code 1-1-1-1-1}, which would pass
     * startup and never match a signed id.
     */
    private static boolean isCanonicalUuid(String key) {
        try {
            return key.equals(UUID.fromString(key).toString());
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    private static List<String> normalizeSegments(List<String> segments) {
        return segments.stream()
                .filter(segment -> segment != null && !segment.isBlank())
                .map(segment -> segment.trim().toLowerCase(Locale.ROOT))
                .distinct()
                .toList();
    }

    /**
     * Checks whether an organization can use one public service segment.
     *
     * @param organizationId signed `org_id` claim
     * @param serviceSegment public path segment resolved from the matched route
     * @return whether the organization enables this segment
     */
    public boolean serviceEnabled(String organizationId, String serviceSegment) {
        if (organizationId == null || organizationId.isBlank()
                || serviceSegment == null || serviceSegment.isBlank()) {
            return false;
        }
        List<String> enabled = enabledServices.get(organizationId.trim().toLowerCase(Locale.ROOT));
        if (enabled == null) {
            enabled = defaultEnabledServices;
        }
        return enabled.contains(ALL_SERVICES)
                || enabled.contains(serviceSegment.toLowerCase(Locale.ROOT));
    }
}
