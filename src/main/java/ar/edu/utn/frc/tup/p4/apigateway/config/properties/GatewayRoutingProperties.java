package ar.edu.utn.frc.tup.p4.apigateway.config.properties;

import ar.edu.utn.frc.tup.p4.apigateway.routing.OrganizationRouteClass;
import jakarta.validation.constraints.NotEmpty;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.http.HttpMethod;
import org.springframework.util.AntPathMatcher;
import org.springframework.validation.annotation.Validated;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

// The derivation from the spec in one place, and only in one direction: the
// inverse (segment -> serviceId) is not here and must not be. Rebuilding it
// would force the assumption that every serviceId ends in "-service"; a team
// registering as plain "cursos" breaks the round trip with nothing warning.
// The resolved destination is read from the route's host, which is the exact
// serviceId of the allowlist (ServiceAudienceFilter).
@Validated
@ConfigurationProperties(prefix = "gateway.routing")
@SuppressWarnings({"PMD.CommentSize", "PMD.UnusedAssignment"})
public record GatewayRoutingProperties(@NotEmpty List<String> allowlist,
                                       String serviceIdSuffix,
                                       String pathPrefix,
                                       OrganizationRouteClasses organizationRouteClasses) {

    /** Matches declared route patterns against the request path. */
    private static final AntPathMatcher ROUTE_PATHS = new AntPathMatcher();

    /** Weight of a literal path character when ranking the most specific pattern. */
    private static final int SPECIFICITY_LITERAL_WEIGHT = 10;

    /** Priority of a platform route when two declared classes match. */
    private static final int CLASS_PRIORITY_PLATFORM = 3;

    /** Priority of an orgless service route when two declared classes match. */
    private static final int CLASS_PRIORITY_SERVICE_ORGLESS = 2;

    /** Priority of a tenant service route when two declared classes match. */
    private static final int CLASS_PRIORITY_SERVICE_TENANT = 1;

    /** Priority of a service-only internal route when two declared classes match. */
    private static final int CLASS_PRIORITY_SERVICE_INTERNAL = 4;

    /** Priority of a public route when two declared classes match. */
    private static final int CLASS_PRIORITY_PUBLIC = 4;

    /**
     * Compatibility constructor for route-locator callers that do not need
     * to override the organization route classes.
     */
    public GatewayRoutingProperties(List<String> allowedServices, String suffix, String prefix) {
        this(allowedServices, suffix, prefix, OrganizationRouteClasses.defaults());
    }

    /**
     * Normalizes the optional route classes so a missing block keeps the
     * historical matrix.
     */
    @ConstructorBinding
    public GatewayRoutingProperties {
        organizationRouteClasses = organizationRouteClasses == null
                ? OrganizationRouteClasses.defaults() : organizationRouteClasses;
    }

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

    /**
     * Classifies a request method and path using patterns configured alongside
     * the gateway allowlist. Public paths keep the existing public-route
     * matcher as their source of truth.
     *
     * @param path request path without its query string
     * @param method HTTP method of the request
     * @param publicRoute whether the existing public-route matcher matched it
     * @return the configured class, or {@code null} when no class is declared
     */
    public OrganizationRouteClass organizationRouteClass(String path, HttpMethod method, boolean publicRoute) {
        if (publicRoute) {
            return OrganizationRouteClass.PUBLIC;
        }
        return organizationRouteClasses.match(path, method);
    }

    /**
     * Route-class method and path patterns configured under
     * {@code gateway.routing}.
     *
     * @param platform routes that may omit organization context
     * @param serviceInternal service-only routes that require the signed organization
     * @param serviceOrgless authenticated service routes without organization
     * @param serviceTenant service routes that require the signed organization
     */
    public record OrganizationRouteClasses(List<RoutePattern> platform,
                                           List<RoutePattern> serviceInternal,
                                           List<RoutePattern> serviceOrgless,
                                           List<RoutePattern> serviceTenant) {

        /**
         * Keeps both lists immutable and free of null entries.
         */
        public OrganizationRouteClasses {
            platform = immutable(platform);
            serviceInternal = immutable(serviceInternal);
            serviceOrgless = immutable(serviceOrgless);
            serviceTenant = immutable(serviceTenant);
        }

        /** Default patterns preserve existing platform paths and tenant routes. */
        public static OrganizationRouteClasses defaults() {
            List<RoutePattern> serviceInternal = patterns("/api/llm/internal/**");
            List<RoutePattern> serviceOrgless = new ArrayList<>(patterns(
                    "/api/users/internal/authz/**", "/api/practical-challenge/assessment/**"));
            serviceOrgless.addAll(getPatterns(
                    "/api/users/actuator/health", "/api/users/actuator/health/**",
                    "/api/users/actuator/prometheus",
                    "/api/backoffice/parameters", "/api/backoffice/parameters/{key}",
                    "/api/backoffice/parameters/definitions", "/api/backoffice/parameters/definitions/{key}",
                    "/api/backoffice/parameters/capabilities", "/api/backoffice/parameters/course-defaults",
                    "/api/backoffice/parameters/course-defaults/{key}",
                    "/api/sandbox/sql/operations/capability"));
            List<RoutePattern> serviceTenant = new ArrayList<>(getPatterns(
                    "/api/backoffice/parameters/course-defaults/effective"));
            serviceTenant.addAll(patterns("/api/*/**"));
            List<RoutePattern> platform = new ArrayList<>(patterns(
                    "/api/users/platform/**", "/api/notifications/admin/**",
                            "/api/llm/admin/**", "/api/llm/v1/help/manuals", "/api/llm/v1/help/manuals/**",
                            "/api/backoffice/audit/**", "/api/users/me",
                            "/api/users/me/**", "/api/users/auth/**", "/api/users/permissions/catalogue",
                            "/api/users/packs", "/api/users/packs/**", "/api/users/access/**",
                            "/api/users/admin/legal/**"));
            platform.addAll(platformSummaryExportPatterns());
            return new OrganizationRouteClasses(platform, serviceInternal, serviceOrgless, serviceTenant);
        }

        private static List<RoutePattern> immutable(List<RoutePattern> values) {
            return values == null ? List.of() : values.stream().filter(value -> value != null).toList();
        }

        private static List<RoutePattern> patterns(String... paths) {
            return Stream.of(paths).map(path -> new RoutePattern("*", path)).toList();
        }

        /** Platform export of one organization's period report; the tenant report exports stay tenant. */
        private static List<RoutePattern> platformSummaryExportPatterns() {
            String base = "/api/backoffice/platform/organizations/{organizationId}/summary-exports";
            return List.of(new RoutePattern("POST", base),
                    new RoutePattern("GET", base + "/{jobId}"),
                    new RoutePattern("GET", base + "/{jobId}/download"));
        }

        private static List<RoutePattern> getPatterns(String... paths) {
            return Stream.of(paths).map(path -> new RoutePattern("GET", path)).toList();
        }

        OrganizationRouteClass match(String path, HttpMethod method) {
            if (path == null || method == null) {
                return null;
            }
            List<RouteMatch> matches = new ArrayList<>();
            addMatches(matches, platform, OrganizationRouteClass.PLATFORM, path, method);
            addMatches(matches, serviceInternal, OrganizationRouteClass.SERVICE_INTERNAL, path, method);
            addMatches(matches, serviceOrgless, OrganizationRouteClass.SERVICE_ORGLESS, path, method);
            addMatches(matches, serviceTenant, OrganizationRouteClass.SERVICE_TENANT, path, method);
            return matches.stream().max(Comparator.comparingInt(RouteMatch::specificity)
                            .thenComparingInt(match -> classPriority(match.routeClass())))
                    .map(RouteMatch::routeClass).orElse(null);
        }

        private static void addMatches(List<RouteMatch> matches, List<RoutePattern> patterns,
                                       OrganizationRouteClass routeClass, String path, HttpMethod method) {
            patterns.stream().filter(pattern -> pattern.matches(path, method))
                    .forEach(pattern -> matches.add(new RouteMatch(routeClass, pattern.specificity())));
        }

        private static int classPriority(OrganizationRouteClass routeClass) {
            return switch (routeClass) {
                case PLATFORM -> CLASS_PRIORITY_PLATFORM;
                case SERVICE_INTERNAL -> CLASS_PRIORITY_SERVICE_INTERNAL;
                case SERVICE_ORGLESS -> CLASS_PRIORITY_SERVICE_ORGLESS;
                case SERVICE_TENANT -> CLASS_PRIORITY_SERVICE_TENANT;
                case PUBLIC -> CLASS_PRIORITY_PUBLIC;
            };
        }
    }

    /**
     * One method and path declaration; {@code *} as method matches every verb.
     *
     * @param method HTTP method, or {@code *} for every verb
     * @param path Ant pattern matched against the request path
     */
    public record RoutePattern(String method, String path) {

        private boolean matches(String requestPath, HttpMethod requestMethod) {
            String verb = normalizedMethod();
            String pattern = normalizedPath();
            return !pattern.isBlank() && ("*".equals(verb) || verb.equals(requestMethod.name()))
                    && ROUTE_PATHS.match(pattern, requestPath);
        }

        /**
         * Method as declared, defaulted to every verb and upper case.
         *
         * @return the normalized HTTP method
         */
        private String normalizedMethod() {
            return method == null || method.isBlank() ? "*" : method.trim().toUpperCase(Locale.ROOT);
        }

        /**
         * Path as declared, trimmed.
         *
         * @return the normalized Ant pattern
         */
        private String normalizedPath() {
            return path == null ? "" : path.trim();
        }

        private int specificity() {
            String pattern = normalizedPath();
            String literalPath = pattern.replaceAll("\\{[^}]*}", "")
                    .replace("**", "").replace("*", "").replace("?", "");
            int wildcardCount = pattern.length() - pattern.replace("*", "").replace("?", "").length();
            return literalPath.length() * SPECIFICITY_LITERAL_WEIGHT - wildcardCount * 2
                    + ("*".equals(normalizedMethod()) ? 0 : 1);
        }
    }

    /**
     * One declared class that matched, with its specificity.
     *
     * @param routeClass class declared by the pattern
     * @param specificity rank of the matching pattern
     */
    private record RouteMatch(OrganizationRouteClass routeClass, int specificity) {
    }
}
