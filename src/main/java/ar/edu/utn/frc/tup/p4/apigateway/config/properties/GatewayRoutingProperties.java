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
public record GatewayRoutingProperties(@NotEmpty List<String> allowlist,
                                       String serviceIdSuffix,
                                       String pathPrefix,
                                       OrganizationRouteClasses organizationRouteClasses) {

    private static final AntPathMatcher ROUTE_PATHS = new AntPathMatcher();

    /**
     * Compatibility constructor for route-locator callers that do not need
     * to override the organization route classes.
     */
    public GatewayRoutingProperties(List<String> allowlist, String serviceIdSuffix, String pathPrefix) {
        this(allowlist, serviceIdSuffix, pathPrefix, OrganizationRouteClasses.defaults());
    }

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
     */
    public record OrganizationRouteClasses(List<RoutePattern> platform,
                                           List<RoutePattern> serviceOrgless,
                                           List<RoutePattern> serviceTenant) {

        public OrganizationRouteClasses {
            platform = immutable(platform);
            serviceOrgless = immutable(serviceOrgless);
            serviceTenant = immutable(serviceTenant);
        }

        /** Default patterns preserve existing platform paths and tenant routes. */
        public static OrganizationRouteClasses defaults() {
            List<RoutePattern> serviceOrgless = new ArrayList<>(patterns(
                    "/api/users/internal/authz/**", "/api/practical-challenge/assessment/**"));
            serviceOrgless.addAll(getPatterns(
                    "/api/users/actuator/health", "/api/users/actuator/health/**",
                    "/api/users/actuator/prometheus",
                    "/api/backoffice/parameters", "/api/backoffice/parameters/{key}",
                    "/api/backoffice/parameters/definitions", "/api/backoffice/parameters/definitions/{key}",
                    "/api/backoffice/parameters/capabilities", "/api/backoffice/parameters/course-defaults",
                    "/api/backoffice/parameters/course-defaults/{key}"));
            List<RoutePattern> serviceTenant = new ArrayList<>(getPatterns(
                    "/api/backoffice/parameters/course-defaults/effective"));
            serviceTenant.addAll(patterns("/api/*/**"));
            return new OrganizationRouteClasses(
                    patterns("/api/users/platform/**", "/api/notifications/admin/**",
                            "/api/llm/admin/**", "/api/backoffice/audit/**", "/api/users/me",
                            "/api/users/me/**", "/api/users/auth/**", "/api/users/permissions/catalogue",
                            "/api/users/packs", "/api/users/packs/**", "/api/users/access/**"),
                    serviceOrgless, serviceTenant);
        }

        private static List<RoutePattern> immutable(List<RoutePattern> values) {
            return values == null ? List.of() : values.stream().filter(value -> value != null).toList();
        }

        private static List<RoutePattern> patterns(String... paths) {
            return Stream.of(paths).map(path -> new RoutePattern("*", path)).toList();
        }

        private static List<RoutePattern> getPatterns(String... paths) {
            return Stream.of(paths).map(path -> new RoutePattern("GET", path)).toList();
        }

        private OrganizationRouteClass match(String path, HttpMethod method) {
            if (path == null || method == null) {
                return null;
            }
            List<RouteMatch> matches = new ArrayList<>();
            addMatches(matches, platform, OrganizationRouteClass.PLATFORM, path, method);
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
                case PLATFORM -> 3;
                case SERVICE_ORGLESS -> 2;
                case SERVICE_TENANT -> 1;
                case PUBLIC -> 4;
            };
        }
    }

    /** One method and path declaration; {@code *} as method matches every verb. */
    public record RoutePattern(String method, String path) {

        public RoutePattern {
            method = method == null || method.isBlank() ? "*" : method.trim().toUpperCase(Locale.ROOT);
            path = path == null ? "" : path.trim();
        }

        private boolean matches(String requestPath, HttpMethod requestMethod) {
            return !path.isBlank() && ("*".equals(method) || method.equals(requestMethod.name()))
                    && ROUTE_PATHS.match(path, requestPath);
        }

        private int specificity() {
            String literalPath = path.replaceAll("\\{[^}]*}", "")
                    .replace("**", "").replace("*", "").replace("?", "");
            int wildcardCount = path.length() - path.replace("*", "").replace("?", "").length();
            return literalPath.length() * 10 - wildcardCount * 2 + ("*".equals(method) ? 0 : 1);
        }
    }

    private record RouteMatch(OrganizationRouteClass routeClass, int specificity) {
    }
}
