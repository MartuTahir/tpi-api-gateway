package ar.edu.utn.frc.tup.p4.apigateway.filters;

import ar.edu.utn.frc.tup.p4.apigateway.constants.GatewayErrorCode;
import ar.edu.utn.frc.tup.p4.apigateway.constants.PrincipalType;
import ar.edu.utn.frc.tup.p4.apigateway.security.CookieOrHeaderBearerConverter;
import ar.edu.utn.frc.tup.p4.apigateway.security.AgentTokenShapeValidator;
import ar.edu.utn.frc.tup.p4.apigateway.security.AssessmentTokenShapeValidator;
import ar.edu.utn.frc.tup.p4.apigateway.web.ProblemWriter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Optional;

/**
 * Pipeline step 5 - @Order(40).
 *
 * Defence in depth. It checks the SHAPE of the token, not the permission:
 * this is NOT authorizing by role (R3). There is no comparison against ADMIN,
 * PROFESSOR or STUDENT in this class, and there must never be one.
 */
@Component
public class PrivateRouteGuard implements GlobalFilter, Ordered {

    /** Exchange attribute key holding the validated JWT for downstream filters. */
    public static final String ATTR_JWT = "gateway.jwt";
    /** Class logger. */
    private static final Logger LOG = LoggerFactory.getLogger(PrivateRouteGuard.class);

    /** Pipeline position: after public-route guard, before session/account guards. */
    private static final int ORDER = 40;

    /** Writes the 401 when the token shape is rejected. */
    private final ProblemWriter problems;

    /**
     * Creates the guard with the writer of its rejections.
     *
     * @param problemWriter writer of the 401 problem response
     */
    public PrivateRouteGuard(ProblemWriter problemWriter) {
        this.problems = problemWriter;
    }

    /**
     * Validates the JWT shape on non-public routes and forwards it downstream.
     * Overrides MUST keep the {@code ATTR_JWT} attribute and order contract.
     * @param exchange current exchange; may carry the public-route flag.
     * @param chain    next filter chain; must be invoked on success.
     * @return Mono completing after the chain or the rejection response.
     */
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        if (Boolean.TRUE.equals(exchange.getAttribute(PublicRouteGuard.ATTR_IS_PUBLIC))) {
            return chain.filter(exchange);
        }

        // The absent/present decision is resolved into an Optional BEFORE the
        // chain runs. Deciding it with switchIfEmpty on the downstream would
        // be wrong: chain.filter() returns Mono<Void>, which ALSO completes
        // empty, so every valid request would be rejected with a 401.
        return ReactiveSecurityContextHolder.getContext()
                .map(SecurityContext::getAuthentication)
                .filter(Authentication::isAuthenticated)
                .map(Authentication::getPrincipal)
                .filter(Jwt.class::isInstance)
                .map(Jwt.class::cast)
                .map(Optional::of)
                .defaultIfEmpty(Optional.empty())
                .flatMap(maybe -> {
                    if (maybe.isEmpty()) {
                        return reject(exchange);
                    }
                    Jwt jwt = maybe.get();
                    String reason = checkShape(jwt, exchange);
                    if (reason != null) {
                        LOG.warn("JWT_REJECTED reason={} sub={}", reason, jwt.getSubject());
                        return reject(exchange);
                    }
                    exchange.getAttributes().put(ATTR_JWT, jwt);
                    return chain.filter(exchange);
                });
    }

    /**
     * Checks each principal's token shape and bearer channel. Assessment shape
     * is shared with the pre-routing revocation guard.
     * @param jwt      validated JWT carried by the security context.
     * @param exchange current exchange; provides the bearer channel.
     * @return rejection reason, or {@code null} when the token is well formed.
     */
    private String checkShape(Jwt jwt, ServerWebExchange exchange) {
        String type = jwt.getClaimAsString("type");
        if (type == null) {
            return "claim-missing-type";
        }

        PrincipalType principalType;
        try {
            principalType = PrincipalType.from(type);
        } catch (IllegalArgumentException e) {
            return "type-unknown";
        }

        CookieOrHeaderBearerConverter.Channel channel =
                exchange.getAttribute(CookieOrHeaderBearerConverter.ATTR_CHANNEL);
        return switch (principalType) {
            case ASSESSMENT -> {
                AssessmentTokenShapeValidator.Result result =
                        AssessmentTokenShapeValidator.validate(jwt, channel);
                yield result.valid() ? null : result.reason();
            }
            case AGENT -> {
                AgentTokenShapeValidator.Result result =
                        AgentTokenShapeValidator.validate(jwt, channel);
                yield result.valid() ? null : result.reason();
            }
            case USER -> checkUserShape(jwt, channel);
            case SERVICE -> checkServiceShape(jwt, channel);
        };
    }

    private String checkUserShape(Jwt jwt, CookieOrHeaderBearerConverter.Channel channel) {
        if (jwt.getSubject() == null || jwt.getSubject().isBlank()) {
            return "claim-missing-sub";
        }
        List<String> roles = jwt.getClaimAsStringList("roles");
        if (roles == null || roles.isEmpty()) {
            return "claim-missing-roles";
        }
        if (channel != CookieOrHeaderBearerConverter.Channel.COOKIE) {
            return "person-via-header";
        }
        return null;
    }

    private String checkServiceShape(Jwt jwt, CookieOrHeaderBearerConverter.Channel channel) {
        if (jwt.getSubject() == null || jwt.getSubject().isBlank()) {
            return "claim-missing-sub";
        }
        List<String> roles = jwt.getClaimAsStringList("roles");
        if (roles == null || roles.isEmpty()) {
            return "claim-missing-roles";
        }
        // A service token WITHOUT the MS role is not a service token.
        if (!roles.contains("MS")) {
            return "service-without-MS";
        }
        if (channel != CookieOrHeaderBearerConverter.Channel.HEADER) {
            return "service-via-cookie";
        }
        return null;
    }

    private Mono<Void> reject(ServerWebExchange exchange) {
        return problems.write(exchange, GatewayErrorCode.UNAUTHENTICATED,
                "Not authenticated", "The token is not valid for this route.");
    }

    /**
     * Runs after public-route classification and before session/account guards.
     * Overrides MUST keep the security ordering contract.
     *
     * @return the filter execution order (lower runs first).
     */
    @Override
    public int getOrder() {
        return ORDER;
    }
}
