package ar.edu.utn.frc.tup.p4.apigateway.config.properties;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Service access matrix with a closed default for organizations without an entry.
 *
 * @param enabledServices explicit organization overrides
 * @param defaultEnabledServices default segments for unlisted organizations; empty means closed
 * @param tupOrganizationId seeded TUP id or bootstrap slug
 */
@ConfigurationProperties(prefix = "gateway.organizations")
public record OrganizationProperties(Map<String, List<String>> enabledServices,
                                      List<String> defaultEnabledServices,
                                      String tupOrganizationId) {

    /** Slug used as the default map entry for the first organization. */
    public static final String TUP_SLUG = "tup";
    /** Wildcard enabling every allowlisted service segment for an organization. */
    public static final String ALL_SERVICES = "*";

    /**
     * Normalizes organization keys and service segments.
     * A null default leaves unlisted organizations closed.
     *
     * @param enabledServices explicit organization overrides
     * @param defaultEnabledServices default segments for unlisted organizations
     * @param tupOrganizationId seeded TUP id or bootstrap slug
     */
    @SuppressWarnings("PMD.UnusedAssignment")
    public OrganizationProperties {
        Map<String, List<String>> normalized = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        if (enabledServices != null) {
            enabledServices.forEach((organization, segments) -> {
                if (organization != null && segments != null) {
                    normalized.put(organization.trim(), normalizeSegments(segments));
                }
            });
        }
        if (!normalized.containsKey(TUP_SLUG)) {
            normalized.put(TUP_SLUG, List.of(ALL_SERVICES));
        }
        enabledServices = Collections.unmodifiableMap(normalized);
        defaultEnabledServices = defaultEnabledServices == null
                ? List.of() : normalizeSegments(defaultEnabledServices);
        tupOrganizationId = tupOrganizationId == null || tupOrganizationId.isBlank()
                ? TUP_SLUG : tupOrganizationId.trim();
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
     * @param organizationSlug optional signed slug claim
     * @param serviceSegment public path segment resolved from the matched route
     * @return whether the organization enables this segment
     */
    public boolean serviceEnabled(String organizationId, String organizationSlug,
                                  String serviceSegment) {
        if (organizationId == null || organizationId.isBlank()
                || serviceSegment == null || serviceSegment.isBlank()) {
            return false;
        }
        String key = organizationId.equalsIgnoreCase(tupOrganizationId)
                ? TUP_SLUG : organizationId;
        List<String> enabled = enabledServices.get(key);
        if (enabled == null && organizationSlug != null && !organizationSlug.isBlank()) {
            enabled = enabledServices.get(organizationSlug);
        }
        if (enabled == null) {
            enabled = defaultEnabledServices;
        }
        return enabled.contains(ALL_SERVICES)
                || enabled.contains(serviceSegment.toLowerCase(Locale.ROOT));
    }
}
