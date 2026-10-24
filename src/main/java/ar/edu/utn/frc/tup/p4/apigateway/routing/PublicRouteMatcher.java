package ar.edu.utn.frc.tup.p4.apigateway.routing;

import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.server.ServerWebExchange;

/**
 * THE definition of "public route", in one single place.
 */
@Component
// A stateless component: there is nothing to initialise, so the constructor
// PMD asks for cannot be written — an empty one trips UnnecessaryConstructor.
@SuppressWarnings("PMD.AtLeastOneConstructor")
public class PublicRouteMatcher {

    // It used to live in two languages with two semantics: SecurityConfig with
    // Ant and PublicRouteGuard splitting the path by "/" and looking at the
    // fourth segment. Two matchers for the same concept diverge at the edges
    // (trailing slash, empty segments, uppercase): changing one but not the
    // other opens a gap in one direction or another. Now both consume this.
    //
    // The rate-limit's expensive-routes are ANOTHER thing (an operator list,
    // not the §5 public convention) and keep their own matcher.

    /** The §5 convention: /api/{name}/public/**. SecurityConfig uses it too. */
    public static final String API_PUBLIC_PATTERN = "/api/*/public/**";
    /** Notifications webhook authenticated by its own token in Notifications. */
    public static final String MAIL_BOUNCE_WEBHOOK_PATH = "/api/notifications/mailing/bounces";

    /** Ant path matcher instance for evaluating route patterns. */
    private static final AntPathMatcher MATCHER = new AntPathMatcher();

    /**
     * Evaluates whether the given path matches any configured public pattern.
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
                || MATCHER.match(MAIL_BOUNCE_WEBHOOK_PATH, path)
                || MATCHER.match(API_PUBLIC_PATTERN, path);
    }

    /**
     * Adds exact desktop exemptions using method, raw path and query.
     *
     * @param exchange the request to classify
     * @return {@code true} when the request needs no browser token at the gateway
     */
    public boolean isPublic(ServerWebExchange exchange) {
        if (exchange == null) {
            return false;
        }
        return TeacherGitRouteMatcher.isPublicDesktop(exchange)
                || isPublic(exchange.getRequest().getPath().value());
    }
}
