package ar.edu.utn.frc.tup.p4.apigateway.filters;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.AccountGateProperties;
import ar.edu.utn.frc.tup.p4.apigateway.constants.ErrorTypes;
import ar.edu.utn.frc.tup.p4.apigateway.constants.PrincipalType;
import ar.edu.utn.frc.tup.p4.apigateway.security.PrincipalContext;
import ar.edu.utn.frc.tup.p4.apigateway.web.ProblemDetails;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.URI;
import java.util.Map;

/**
 * Pipeline step 6 - @Order(5) - DEC-23 - the COARSE account-status gate.
 *
 * <p>If the principal is a person and the account is not enabled, only the
 * exempt prefixes and {@code /api/{x}/public/**} are allowed. Exempt prefixes
 * live in {@code gateway.account-gate.exempt-prefixes}. This does NOT violate
 * R3: it never reads `roles` — account status is "who you are", not a role.
 */
@Component
// Refactoring this guard to shave one point off the threshold was ruled out:
// it decides whether a disabled account gets through, and the order of its
// checks is the contract.
@SuppressWarnings("PMD.CognitiveComplexity")
public class AccountStateGuard implements GlobalFilter, Ordered {

    /** Logger. */
    private static final Logger LOG = LoggerFactory.getLogger(AccountStateGuard.class);
    /** Ant matcher for the exempt prefixes. */
    private static final AntPathMatcher MATCHER = new AntPathMatcher();
    /**
     * Pipeline position: after PrivateRouteGuard (40), before
     * ServiceAudienceFilter (60).
     */
    private static final int ORDER = 50;

    /** Account gate properties (exempt prefixes). */
    private final AccountGateProperties gate;

    /**
     * Creates the guard with the account gate configuration.
     *
     * @param properties account gate properties (exempt prefixes)
     */
    public AccountStateGuard(AccountGateProperties properties) {
        this.gate = properties;
    }

    /**
     * Rejects requests whose person account is not enabled, except on the
     * exempt prefixes.
     *
     * @param exchange the current server exchange
     * @param chain    the gateway filter chain
     * @return a mono that completes when the request is handled
     */
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        if (Boolean.TRUE.equals(exchange.getAttribute(PublicRouteGuard.ATTR_IS_PUBLIC))) {
            return chain.filter(exchange);
        }
        Jwt jwt = exchange.getAttribute(PrivateRouteGuard.ATTR_JWT);
        if (jwt == null || !PrincipalType.USER.matches(jwt.getClaimAsString("type"))) {
            return chain.filter(exchange);   // non-user principals have no account state
        }

        String est = jwt.getClaimAsString("est");
        Boolean pwd = PrincipalContext.booleanClaim(jwt, "pwd");
        Boolean onb = PrincipalContext.booleanClaim(jwt, "onb");

        // DEC-44: all three are MANDATORY in a person token. Missing means a
        // users-service that does not emit them yet: it is rejected, and the
        // log names which one is missing.
        if (est == null || pwd == null || onb == null) {
            LOG.warn("JWT_REJECTED reason=claim-missing claim={} sub={}",
                    est == null ? "est" : pwd == null ? "pwd" : "onb", jwt.getSubject());
            return ProblemDetails.write(exchange, HttpStatus.UNAUTHORIZED,
                    ErrorTypes.NOT_AUTHENTICATED, "Not authenticated",
                    "The token is not valid for this route.");
        }

        boolean enabled = "ACTIVE".equals(est) && !pwd && !onb;
        if (enabled) {
            return chain.filter(exchange);
        }

        // Not enabled: it can only talk to the exempt prefixes.
        String path = exchange.getRequest().getPath().value();
        boolean exempt = gate.exemptPrefixes().stream()
                .anyMatch(prefix -> MATCHER.match(prefix, path));
        if (exempt) {
            return chain.filter(exchange);
        }

        // The SAME types users-service returns from its fine gates, so the
        // frontend has a single handling branch.
        if (!"ACTIVE".equals(est)) {
            return reject(exchange, ErrorTypes.PENDING_ACCOUNT, "Account pending validation",
                    "The account is not active.", Map.of("account_status", est));
        }
        if (pwd) {
            return reject(exchange, ErrorTypes.PASSWORD_CHANGE_REQUIRED,
                    "Password change required",
                    "You must change your password before continuing.", Map.of());
        }
        return reject(exchange, ErrorTypes.ONBOARDING_PENDING, "Onboarding pending",
                "Complete the onboarding before continuing.", Map.of());
    }

    private Mono<Void> reject(ServerWebExchange exchange, URI type, String title,
                              String detail, Map<String, Object> extras) {
        exchange.getAttributes().put(ProblemDetails.ATTR_EXTRAS, extras);
        return ProblemDetails.write(exchange, HttpStatus.FORBIDDEN, type, title, detail);
    }

    /**
     * The lower order value runs first; 50 places this guard after
     * PrivateRouteGuard (40) and before ServiceAudienceFilter (60).
     *
     * @return the filter order
     */
    @Override
    public int getOrder() {
        return ORDER;
    }
}
