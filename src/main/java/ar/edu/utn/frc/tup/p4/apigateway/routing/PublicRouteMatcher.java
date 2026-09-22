package ar.edu.utn.frc.tup.p4.apigateway.routing;

import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;

/**
 * Single definition of public route patterns across the gateway.
 * Subclasses may extend this component to customize route matching.
 */
@Component
public class PublicRouteMatcher {

    /** The §5 convention: /api/{name}/public/**. SecurityConfig uses it too. */
    public static final String API_PUBLIC_PATTERN = "/api/*/public/**";

    /** Ant path matcher instance for evaluating route patterns. */
    private static final AntPathMatcher MATCHER = new AntPathMatcher();

    /**
     * Evaluates whether the given path matches any configured public pattern.
     * Subclasses may safely override this method to customize route matching.
     *
     * @param path the request path to evaluate
     * @return {@code true} if the path is public, {@code false} otherwise
     */
    public boolean isPublic(String path) {
        if (path == null) {
            return false;
        }
        return MATCHER.match("/.well-known/**", path)
                || MATCHER.match("/fallback/**", path)
                || MATCHER.match(API_PUBLIC_PATTERN, path);
    }
}
