package ar.edu.utn.frc.tup.p4.apigateway.config.properties;

import ar.edu.utn.frc.tup.p4.apigateway.security.AgentTokenShapeValidator;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.web.util.pattern.PathPatternParser;

import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Settings of the agent principal: revocation read and route allowlist.
 * Routes live in {@code agent-routes.yml}; anything unlisted is denied.
 *
 * @param readTimeout maximum duration of one Redis read
 * @param retryAfter advertised retry delay when Redis cannot be checked
 * @param routes closed list of (method, path template, scope) the agent may call
 */
@ConfigurationProperties(prefix = "gateway.agent")
public record AgentProperties(Duration readTimeout, Duration retryAfter, List<Route> routes) {

    /** Methods an allowlist entry may declare. */
    private static final Set<String> METHODS = Set.of("GET", "POST", "PUT", "PATCH", "DELETE");

    /**
     * One allowed route of the agent allowlist.
     *
     * @param method exact HTTP method
     * @param path gateway path template; a variable matches one segment
     * @param scope agent scope the token must carry
     * @param maxBodyBytes optional body ceiling; also requires Content-Length
     */
    public record Route(String method, String path, String scope, Long maxBodyBytes) {
    }

    /** Validates operational durations and the allowlist at application startup. */
    public AgentProperties {
        if (readTimeout == null || readTimeout.isZero() || readTimeout.isNegative()) {
            throw new IllegalArgumentException("Agent read timeout must be positive");
        }
        if (retryAfter == null || retryAfter.compareTo(Duration.ofSeconds(1)) < 0) {
            throw new IllegalArgumentException("Agent retry delay must be at least one second");
        }
        routes = routes == null ? List.of() : List.copyOf(routes);
        validate(routes);
    }

    @SuppressWarnings("PMD.UnusedPrivateMethod")
    private static void validate(List<Route> entries) {
        Set<String> seen = new HashSet<>();
        for (Route route : entries) {
            validateRoute(route);
            if (!seen.add(route.method().toUpperCase(Locale.ROOT) + " " + route.path())) {
                throw new IllegalArgumentException("Agent route is declared twice: " + route);
            }
        }
    }

    private static void validateRoute(Route route) {
        if (route.method() == null || !METHODS.contains(route.method().toUpperCase(Locale.ROOT))) {
            throw new IllegalArgumentException("Agent route has an invalid method: " + route);
        }
        if (route.path() == null || !route.path().startsWith("/api/") || route.path().contains("**")
                || route.path().endsWith("/")) {
            throw new IllegalArgumentException("Agent route has an invalid path: " + route);
        }
        PathPatternParser.defaultInstance.parse(route.path());
        if (route.scope() == null || !AgentTokenShapeValidator.SCOPE_CATALOG.contains(route.scope())) {
            throw new IllegalArgumentException("Agent route has an unknown scope: " + route);
        }
        if (route.maxBodyBytes() != null && route.maxBodyBytes() <= 0) {
            throw new IllegalArgumentException("Agent route has a non-positive body limit: " + route);
        }
    }
}
