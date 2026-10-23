package ar.edu.utn.frc.tup.p4.apigateway.routing;

import org.springframework.http.HttpMethod;
import org.springframework.web.server.ServerWebExchange;

import java.util.regex.Pattern;

/**
 * Exact raw method/path/query classifier. Only desktop Git and exchange skip
 * browser authentication; Practical still verifies their credentials.
 */
public final class TeacherGitRouteMatcher {

    /** Discovery id of the service that owns the teacher local-Git contract. */
    public static final String SERVICE_ID = "practical-challenge-service";

    /** Exact classification of one request. */
    public enum Endpoint {

        /** Not part of the teacher local-Git contract. */
        NONE,

        /** Desktop one-use bootstrap exchange. */
        EXCHANGE,

        /** Desktop Git Smart HTTP transfer. */
        GIT,

        /** Browser authorization management; remains private. */
        MANAGEMENT
    }

    /** Canonical lowercase textual UUID accepted for challenge and authorization ids. */
    private static final Pattern CANONICAL_UUID = Pattern.compile(
            "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");

    /** Length of the canonical UUID text. */
    private static final int UUID_LENGTH = 36;

    /** Private service prefix fixed by the practical-challenge contract. */
    private static final String PRIVATE_PREFIX = "/api/practical-challenge";

    /** Desktop exchange path, with no trailing slash. */
    private static final String EXCHANGE_PATH = PRIVATE_PREFIX + "/git-local/bootstrap/exchange";

    /** Prefix of the challenge-scoped routes. */
    private static final String CHALLENGE_PREFIX = PRIVATE_PREFIX + "/challenges/";

    /** Repository suffix after the challenge id. */
    private static final String REPOSITORY = "/git-local/repository.git";

    /** Browser authorization management suffix after the challenge id. */
    private static final String AUTHORIZATIONS = "/git-local/authorizations";

    /** Ref advertisement endpoint. */
    private static final String INFO_REFS = "/info/refs";

    /** Fetch endpoint. */
    private static final String UPLOAD_PACK = "/git-upload-pack";

    /** Push endpoint. */
    private static final String RECEIVE_PACK = "/git-receive-pack";

    /** The only query the ref advertisement may carry. */
    private static final String UPLOAD_SERVICE_QUERY = "service=git-upload-pack";

    /** The only other query the ref advertisement may carry. */
    private static final String RECEIVE_SERVICE_QUERY = "service=git-receive-pack";

    private TeacherGitRouteMatcher() {
    }

    /**
     * Classifies one exchange using its method, raw path and raw query.
     *
     * @param exchange current server exchange
     * @return the exact endpoint, or {@link Endpoint#NONE}
     */
    public static Endpoint classify(ServerWebExchange exchange) {
        if (exchange == null || exchange.getRequest().getMethod() == null) {
            return Endpoint.NONE;
        }
        return classify(exchange.getRequest().getMethod(),
                exchange.getRequest().getURI().getRawPath(),
                exchange.getRequest().getURI().getRawQuery());
    }

    /**
     * Classifies one raw request.
     *
     * @param method HTTP method
     * @param rawPath raw path, before decoding
     * @param rawQuery raw query, or {@code null} when absent
     * @return the exact endpoint, or {@link Endpoint#NONE}
     */
    public static Endpoint classify(HttpMethod method, String rawPath, String rawQuery) {
        if (method == null || rawPath == null) {
            return Endpoint.NONE;
        }
        Endpoint exchange = classifyExchange(method, rawPath, rawQuery);
        if (exchange != Endpoint.NONE) {
            return exchange;
        }
        String suffix = challengeSuffix(rawPath);
        if (suffix == null) {
            return Endpoint.NONE;
        }
        return switch (method.name()) {
            case "GET" -> classifyGet(suffix, rawQuery);
            case "POST" -> classifyPost(suffix, rawQuery);
            case "DELETE" -> isAuthorizationDelete(suffix, rawQuery) ? Endpoint.MANAGEMENT : Endpoint.NONE;
            default -> Endpoint.NONE;
        };
    }

    /**
     * Tells whether the exchange is one of the two desktop exemptions.
     *
     * @param exchange current server exchange
     * @return {@code true} for the exact exchange or Git combinations
     */
    public static boolean isPublicDesktop(ServerWebExchange exchange) {
        Endpoint endpoint = classify(exchange);
        return endpoint == Endpoint.EXCHANGE || endpoint == Endpoint.GIT;
    }

    /**
     * Tells whether the exchange is the desktop bootstrap exchange.
     *
     * @param exchange current server exchange
     * @return {@code true} for the exact exchange combination
     */
    public static boolean isExchange(ServerWebExchange exchange) {
        return classify(exchange) == Endpoint.EXCHANGE;
    }

    /**
     * Tells whether the exchange is one of the desktop Git combinations.
     *
     * @param exchange current server exchange
     * @return {@code true} for an exact Git Smart HTTP combination
     */
    public static boolean isGit(ServerWebExchange exchange) {
        return classify(exchange) == Endpoint.GIT;
    }

    /**
     * Tells whether the exchange is a browser authorization-management
     * combination. It is routed specially but is never public.
     *
     * @param exchange current server exchange
     * @return {@code true} for an exact management combination
     */
    public static boolean isManagement(ServerWebExchange exchange) {
        return classify(exchange) == Endpoint.MANAGEMENT;
    }

    private static Endpoint classifyExchange(HttpMethod method, String rawPath, String rawQuery) {
        return method == HttpMethod.POST && EXCHANGE_PATH.equals(rawPath) && noQuery(rawQuery)
                ? Endpoint.EXCHANGE : Endpoint.NONE;
    }

    private static String challengeSuffix(String rawPath) {
        if (!rawPath.startsWith(CHALLENGE_PREFIX)) {
            return null;
        }
        String rest = rawPath.substring(CHALLENGE_PREFIX.length());
        if (rest.length() <= UUID_LENGTH) {
            return null;
        }
        String challengeId = rest.substring(0, UUID_LENGTH);
        if (!CANONICAL_UUID.matcher(challengeId).matches()) {
            return null;
        }
        return rest.substring(UUID_LENGTH);
    }

    private static Endpoint classifyGet(String suffix, String rawQuery) {
        if (noQuery(rawQuery) && AUTHORIZATIONS.equals(suffix)) {
            return Endpoint.MANAGEMENT;
        }
        return isRefAdvertisement(suffix, rawQuery) ? Endpoint.GIT : Endpoint.NONE;
    }

    private static Endpoint classifyPost(String suffix, String rawQuery) {
        if (!noQuery(rawQuery)) {
            return Endpoint.NONE;
        }
        if ((REPOSITORY + UPLOAD_PACK).equals(suffix) || (REPOSITORY + RECEIVE_PACK).equals(suffix)) {
            return Endpoint.GIT;
        }
        return AUTHORIZATIONS.equals(suffix) ? Endpoint.MANAGEMENT : Endpoint.NONE;
    }

    private static boolean isRefAdvertisement(String suffix, String rawQuery) {
        return (REPOSITORY + INFO_REFS).equals(suffix)
                && (UPLOAD_SERVICE_QUERY.equals(rawQuery) || RECEIVE_SERVICE_QUERY.equals(rawQuery));
    }

    private static boolean isAuthorizationDelete(String suffix, String rawQuery) {
        if (!noQuery(rawQuery) || !suffix.startsWith(AUTHORIZATIONS + "/")) {
            return false;
        }
        String authorizationId = suffix.substring((AUTHORIZATIONS + "/").length());
        return authorizationId.length() == UUID_LENGTH
                && CANONICAL_UUID.matcher(authorizationId).matches();
    }

    private static boolean noQuery(String rawQuery) {
        return rawQuery == null || rawQuery.isEmpty();
    }
}
