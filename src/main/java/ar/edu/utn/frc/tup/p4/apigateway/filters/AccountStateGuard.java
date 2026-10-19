package ar.edu.utn.frc.tup.p4.apigateway.filters;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.AccountGateProperties;
import ar.edu.utn.frc.tup.p4.apigateway.constants.GatewayErrorCode;
import ar.edu.utn.frc.tup.p4.apigateway.constants.PrincipalType;
import ar.edu.utn.frc.tup.p4.apigateway.security.PrincipalContext;
import ar.edu.utn.frc.tup.p4.apigateway.web.ProblemDetails;
import ar.edu.utn.frc.tup.p4.apigateway.web.ProblemWriter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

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
    /** Wire key of the account status, at the root and in params. */
    private static final String ACCOUNT_STATUS = "account_status";

    /** Account gate properties (exempt prefixes). */
    private final AccountGateProperties gate;

    /** Writes the 401 and 403 rejections. */
    private final ProblemWriter problems;

    /**
     * Creates the guard with the account gate configuration.
     *
     * @param properties account gate properties (exempt prefixes)
     * @param problemWriter writer of the rejection responses
     */
    public AccountStateGuard(AccountGateProperties properties, ProblemWriter problemWriter) {
        this.gate = properties;
        this.problems = problemWriter;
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
            return problems.write(exchange, GatewayErrorCode.UNAUTHENTICATED,
                    "Not authenticated", "The token is not valid for this route.");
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

        // The SAME codes and types users-service returns from its fine gates,
        // so the frontend has a single handling branch. The account status
        // always goes in params; the root `account_status` stays only on the
        // pending-account answer, where clients read it before params existed.
        if (!"ACTIVE".equals(est)) {
            exchange.getAttributes().put(ProblemDetails.ATTR_EXTRAS, Map.of(ACCOUNT_STATUS, est));
            return reject(exchange, GatewayErrorCode.USERS_PENDING_ACCOUNT,
                    "Account pending validation", "The account is not active.", est);
        }
        if (pwd) {
            return reject(exchange, GatewayErrorCode.USERS_PASSWORD_CHANGE_REQUIRED,
                    "Password change required",
                    "You must change your password before continuing.", est);
        }
        return reject(exchange, GatewayErrorCode.USERS_ONBOARDING_PENDING, "Onboarding pending",
                "Complete the onboarding before continuing.", est);
    }

    private Mono<Void> reject(ServerWebExchange exchange, GatewayErrorCode code, String title,
                              String detail, String accountStatus) {
        return problems.write(exchange, code, title, detail, Map.of(ACCOUNT_STATUS, accountStatus));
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
