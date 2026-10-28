package ar.edu.utn.frc.tup.p4.apigateway.security;

import ar.edu.utn.frc.tup.p4.apigateway.routing.PublicRouteMatcher;
import org.springframework.http.HttpCookie;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthenticationToken;
import org.springframework.security.oauth2.server.resource.web.server.authentication.ServerBearerTokenAuthenticationConverter;
import org.springframework.security.web.server.authentication.ServerAuthenticationConverter;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * Step 1 of the pipeline: decides where the raw JWT comes from. The header is
 * ALWAYS tried first, then the {@code fu_at} cookie as a fallback; public
 * routes never decode a token at all.
 */
@Component
public class CookieOrHeaderBearerConverter implements ServerAuthenticationConverter {

    // This step only extends where the raw JWT comes from, without touching the
    // rest of SecurityConfig's contract (Spec "Sesion en Cookies" S02.2/S02.3).
    //
    // Precedence order, and why it matters: service tokens (client_credentials,
    // MS role) never have a browser in the middle and ALWAYS go by header, so
    // with this precedence they do not even look at the cookie. The fu_at
    // cookie is a fallback, not a second channel on equal footing.
    //
    // Everything that runs after authentication (SessionGuard, PrivateRouteGuard,
    // AccountStateGuard, ServiceAudienceFilter, IdentityPropagationFilter) reads
    // the already-decoded Jwt from the SecurityContext or from the ATTR_JWT
    // attribute - none of them looks at the raw transport again. That is why
    // this change stays ENTIRELY encapsulated in Step 1 (verified against
    // SPEC-api-gateway.md S9 before writing this).

    /** Name of the cookie that carries the organization access token. */
    public static final String ACCESS_COOKIE = "fu_at";

    /** Name of the cookie that carries the platform access token. */
    public static final String PLATFORM_ACCESS_COOKIE = "fu_pat";

    /** Request header the platform pages send to select {@link #PLATFORM_ACCESS_COOKIE}. */
    public static final String NAMESPACE_HEADER = "X-Session-Namespace";

    /** Value of {@link #NAMESPACE_HEADER} that selects the platform session. */
    public static final String PLATFORM_NAMESPACE = "platform";

    /** Marks, for whoever needs it later, through which channel the raw token arrived. */
    public static final String ATTR_CHANNEL = "gateway.auth.channel";

    /** Channel through which the raw token reached the gateway. */
    public enum Channel {

        /** The Authorization header. */
        HEADER,

        /** The access-token cookie. */
        COOKIE
    }

    /** Converts a standard {@code Authorization: Bearer} header. */
    private final ServerBearerTokenAuthenticationConverter headerConverter =
            new ServerBearerTokenAuthenticationConverter();

    /** Matcher that reports which routes are public. */
    private final PublicRouteMatcher publicRoutes;

    /**
     * Creates the converter with the matcher that reports public routes.
     *
     * @param routeMatcher the matcher that identifies public routes
     */
    public CookieOrHeaderBearerConverter(PublicRouteMatcher routeMatcher) {
        this.publicRoutes = routeMatcher;
    }

    /**
     * Resolves the raw token from the header, falling back to the cookie;
     * public routes return an empty result so nothing gets decoded.
     *
     * @param exchange the current server exchange
     * @return the authentication token to decode, or an empty {@code Mono}
     */
    @Override
    public Mono<Authentication> convert(ServerWebExchange exchange) {
        // A public route never authenticates, so it must not try to DECODE
        // either: extracting a token here is what makes the request fail.
        //
        // permitAll is an AUTHORIZATION rule, and the AuthenticationWebFilter
        // that oauth2ResourceServer installs runs before it and knows nothing
        // about it: whatever this converter returns gets decoded, and a cookie
        // that fails signature or exp cuts the exchange with a 401 through the
        // authenticationEntryPoint -- on a route that needed no token at all.
        //
        // SessionGuard already skips public routes, with a comment describing
        // this same class of bug, but that skip only covers the SESSION layer
        // (sid against Redis). The decoder is EARLIER and was left uncovered.
        //
        // The trap it closed on: fu_at has Path=/, so the browser attaches it
        // to /refresh and to /login. The frontend reacts to not-authenticated
        // by clearing the session and navigating to /login, which receives the
        // same cookie and answers 401 again -- no way out but deleting cookies
        // by hand. It fires whenever a token stops being valid BEFORE the
        // cookie expires: key rotation, or a browser clock more than the 60 s
        // of JwtTimestampValidator behind.
        //
        // Nothing downstream loses anything: PrivateRouteGuard is the only
        // filter that publishes the Jwt (ATTR_JWT) and it skips public routes,
        // so no guard was reading it here anyway.
        //
        // It asks PublicRouteMatcher, the same one SecurityConfig and
        // SessionGuard use, so "public" keeps meaning one single thing.
        if (publicRoutes.isPublic(exchange)) {
            return Mono.empty();
        }

        return headerConverter.convert(exchange)
                .doOnNext(auth -> exchange.getAttributes().put(ATTR_CHANNEL, Channel.HEADER))
                .switchIfEmpty(Mono.defer(() -> fromCookie(exchange)));
    }

    private Mono<Authentication> fromCookie(ServerWebExchange exchange) {
        // The browser attaches both access cookies to every call, so the request says
        // which session it belongs to. Each namespace reads only its own cookie: a
        // platform page never authenticates with an organization token or the reverse.
        String namespace = exchange.getRequest().getHeaders().getFirst(NAMESPACE_HEADER);
        String cookieName = PLATFORM_NAMESPACE.equalsIgnoreCase(namespace == null ? null : namespace.trim())
                ? PLATFORM_ACCESS_COOKIE
                : ACCESS_COOKIE;
        HttpCookie cookie = exchange.getRequest().getCookies().getFirst(cookieName);
        if (cookie == null || cookie.getValue().isBlank()) {
            return Mono.empty();
        }
        exchange.getAttributes().put(ATTR_CHANNEL, Channel.COOKIE);
        return Mono.just(new BearerTokenAuthenticationToken(cookie.getValue()));
    }
}
