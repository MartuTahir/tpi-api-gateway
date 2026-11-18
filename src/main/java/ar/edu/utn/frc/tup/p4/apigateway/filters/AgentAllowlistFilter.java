package ar.edu.utn.frc.tup.p4.apigateway.filters;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.AgentProperties;
import ar.edu.utn.frc.tup.p4.apigateway.constants.GatewayErrorCode;
import ar.edu.utn.frc.tup.p4.apigateway.constants.PrincipalType;
import ar.edu.utn.frc.tup.p4.apigateway.security.PrincipalContext;
import ar.edu.utn.frc.tup.p4.apigateway.web.ProblemWriter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.PathContainer;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Default-deny allowlist of the agent principal by (method, template, scope).
 * A call not listed in {@code gateway.agent.routes} gets 403 before reaching
 * any service. A raw path that needs normalization is rejected, not fixed.
 */
@Component
public class AgentAllowlistFilter implements GlobalFilter, Ordered {

    /** After the internal-authz guard (61), before the organization guard (65). */
    public static final int ORDER = 63;

    /** Logger for denied agent calls. */
    private static final Logger LOG = LoggerFactory.getLogger(AgentAllowlistFilter.class);
    /** Problem reason for a route that is not on the list. */
    private static final String REASON_ROUTE = "agent-route-not-allowed";
    /** Problem reason for a listed route whose scope the token lacks. */
    private static final String REASON_SCOPE = "agent-scope-missing";
    /** Root and params key carrying the reason. */
    private static final String KEY_REASON = "reason";
    /** Encoded dot, slash, backslash, NUL or percent in a path. */
    private static final Pattern DANGEROUS_ENCODING = Pattern.compile("(?i)%(2e|2f|5c|00|25)");

    /** Compiled entries in declaration order. */
    private final List<Entry> entries;
    /** Writes the 403, 411 and 413 rejections. */
    private final ProblemWriter problems;

    /**
     * One compiled allowlist entry.
     *
     * @param method exact HTTP method
     * @param pattern compiled path template
     * @param scope scope the token must carry
     * @param maxBodyBytes optional body ceiling
     */
    private record Entry(String method, PathPattern pattern, String scope, Long maxBodyBytes) {
    }

    /**
     * Compiles the configured allowlist.
     *
     * @param properties agent settings carrying the route list
     * @param problemWriter writer of the rejection responses
     */
    public AgentAllowlistFilter(AgentProperties properties, ProblemWriter problemWriter) {
        PathPatternParser parser = PathPatternParser.defaultInstance;
        this.entries = properties.routes().stream()
                .map(r -> new Entry(r.method().toUpperCase(Locale.ROOT), parser.parse(r.path()),
                        r.scope(), r.maxBodyBytes()))
                .toList();
        this.problems = problemWriter;
    }

    /**
     * Lets an agent request through only when its method and normalized path
     * match an entry whose scope the token carries.
     *
     * @param exchange current server exchange
     * @param chain remaining gateway filter chain
     * @return the downstream result or a 403/411/413 problem
     */
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        Jwt jwt = exchange.getAttribute(PrivateRouteGuard.ATTR_JWT);
        if (jwt == null || !PrincipalType.AGENT.matches(jwt.getClaimAsString("type"))) {
            return chain.filter(exchange);
        }

        String method = exchange.getRequest().getMethod().name();
        Optional<PathContainer> path = normalizedPath(exchange);
        Optional<Entry> match = path.flatMap(p -> bestMatch(method, p));
        if (match.isEmpty()) {
            LOG.warn("AGENT_ROUTE_DENIED reason={} method={} path={}", REASON_ROUTE, method,
                    exchange.getRequest().getURI().getRawPath());
            return deny(exchange, "This route is not available to agent tokens.", REASON_ROUTE, null);
        }

        Entry entry = match.get();
        if (!PrincipalContext.from(jwt).scopes().contains(entry.scope())) {
            LOG.warn("AGENT_ROUTE_DENIED reason={} method={} required_scope={}", REASON_SCOPE, method,
                    entry.scope());
            return deny(exchange, "The agent token lacks the scope this route requires.", REASON_SCOPE,
                    entry.scope());
        }
        if (entry.maxBodyBytes() != null) {
            long length = exchange.getRequest().getHeaders().getContentLength();
            if (length < 0) {
                return problems.withStatus(exchange, GatewayErrorCode.GATEWAY_REQUEST_REJECTED,
                        HttpStatus.LENGTH_REQUIRED, "Length required",
                        "This route requires a Content-Length header.");
            }
            if (length > entry.maxBodyBytes()) {
                return problems.withStatus(exchange, GatewayErrorCode.GATEWAY_REQUEST_REJECTED,
                        HttpStatus.CONTENT_TOO_LARGE, "Payload too large",
                        "The request body exceeds the limit of this route.");
            }
        }
        return chain.filter(exchange);
    }

    // Most specific entry (a literal beats a template) that matches method and path.
    private Optional<Entry> bestMatch(String method, PathContainer path) {
        return entries.stream()
                .filter(e -> e.method().equals(method) && e.pattern().matches(path))
                .min((a, b) -> PathPattern.SPECIFICITY_COMPARATOR.compare(a.pattern(), b.pattern()));
    }

    // Empty when the raw path is not already in its normal form.
    private static Optional<PathContainer> normalizedPath(ServerWebExchange exchange) {
        String raw = exchange.getRequest().getURI().getRawPath();
        if (raw == null || !raw.startsWith("/") || raw.length() > 1 && raw.endsWith("/")
                || raw.contains("//") || raw.indexOf(';') >= 0 || raw.indexOf('\\') >= 0
                || DANGEROUS_ENCODING.matcher(raw).find()) {
            return Optional.empty();
        }
        PathContainer container = PathContainer.parsePath(raw);
        for (PathContainer.Element element : container.elements()) {
            if (element instanceof PathContainer.PathSegment segment) {
                String decoded = segment.valueToMatch();
                if (".".equals(decoded) || "..".equals(decoded) || decoded.indexOf('/') >= 0
                        || decoded.indexOf('\\') >= 0) {
                    return Optional.empty();
                }
            }
        }
        return Optional.of(container);
    }

    private Mono<Void> deny(ServerWebExchange exchange, String detail, String reason, String requiredScope) {
        Map<String, Object> extras = requiredScope == null
                ? Map.of(KEY_REASON, reason) : Map.of(KEY_REASON, reason, "required_scope", requiredScope);
        exchange.getAttributes().put(ProblemWriter.ATTR_EXTRAS, extras);
        Map<String, Object> params = requiredScope == null
                ? Map.of(KEY_REASON, reason) : Map.of(KEY_REASON, reason, "requiredScope", requiredScope);
        return problems.write(exchange, GatewayErrorCode.FORBIDDEN, "Access denied", detail, params);
    }

    /**
     * Runs after the audience and internal-authz guards and before the
     * organization guard, so a denied route never costs an organization lookup.
     *
     * @return {@value #ORDER}
     */
    @Override
    public int getOrder() {
        return ORDER;
    }
}
