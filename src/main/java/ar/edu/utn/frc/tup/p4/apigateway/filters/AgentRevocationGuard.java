package ar.edu.utn.frc.tup.p4.apigateway.filters;

import ar.edu.utn.frc.tup.p4.apigateway.constants.GatewayErrorCode;
import ar.edu.utn.frc.tup.p4.apigateway.constants.PrincipalType;
import ar.edu.utn.frc.tup.p4.apigateway.routing.PublicRouteMatcher;
import ar.edu.utn.frc.tup.p4.apigateway.security.AgentTokenShapeValidator;
import ar.edu.utn.frc.tup.p4.apigateway.security.AgentValidator;
import ar.edu.utn.frc.tup.p4.apigateway.security.CookieOrHeaderBearerConverter;
import ar.edu.utn.frc.tup.p4.apigateway.web.ProblemWriter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

import java.util.Optional;

/**
 * Rejects an agent JWT whose personal access token is no longer active.
 * The Redis read is uncached so a revocation applies on the next request;
 * when Redis cannot answer, the request is rejected (fail closed).
 */
@Component
public class AgentRevocationGuard implements WebFilter, Ordered {

    /** Logger for agent admission results. */
    private static final Logger LOG = LoggerFactory.getLogger(AgentRevocationGuard.class);
    /** Same position as the assessment guard. */
    private static final int ORDER = 5;

    /** Validates the uncached agent token state. */
    private final AgentValidator validator;
    /** Identifies public routes that bypass private identity checks. */
    private final PublicRouteMatcher publicRoutes;
    /** Writes the 401 and 503 rejections. */
    private final ProblemWriter problems;

    /**
     * Creates the order-5 agent guard.
     *
     * @param agentValidator uncached Redis state validator
     * @param routeMatcher public route matcher shared with other guards
     * @param problemWriter writer of the rejection responses
     */
    public AgentRevocationGuard(AgentValidator agentValidator, PublicRouteMatcher routeMatcher,
                                ProblemWriter problemWriter) {
        this.validator = agentValidator;
        this.publicRoutes = routeMatcher;
        this.problems = problemWriter;
    }

    /**
     * Validates the agent shape and its current Redis key before routing.
     *
     * @param exchange current web exchange
     * @param chain next WebFilter
     * @return request processing result
     */
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        if (publicRoutes.isPublic(exchange)) {
            return chain.filter(exchange);
        }

        return ReactiveSecurityContextHolder.getContext()
                .map(SecurityContext::getAuthentication)
                .filter(Authentication::isAuthenticated)
                .map(Authentication::getPrincipal)
                .filter(Jwt.class::isInstance)
                .map(Jwt.class::cast)
                .filter(jwt -> PrincipalType.AGENT.matches(jwt.getClaimAsString("type")))
                .map(jwt -> AgentTokenShapeValidator.validate(jwt,
                        exchange.getAttribute(CookieOrHeaderBearerConverter.ATTR_CHANNEL)))
                .map(Optional::of)
                .defaultIfEmpty(Optional.empty())
                .flatMap(maybe -> {
                    if (maybe.isEmpty()) {
                        return chain.filter(exchange);
                    }
                    AgentTokenShapeValidator.Result result = maybe.get();
                    if (!result.valid()) {
                        LOG.warn("JWT_REJECTED reason={} type=agent", result.reason());
                        return problems.write(exchange, GatewayErrorCode.UNAUTHENTICATED,
                                "No autenticado", "El token del agente no es válido.");
                    }
                    return validator.verify(result.claims().patId())
                            .flatMap(decision -> handleDecision(exchange, chain, decision));
                });
    }

    private Mono<Void> handleDecision(ServerWebExchange exchange, WebFilterChain chain,
                                      AgentValidator.Decision decision) {
        return switch (decision) {
            case ACTIVE -> chain.filter(exchange);
            case REVOKED -> {
                LOG.info("AGENT_REJECTED reason=pat-key-absent");
                yield problems.write(exchange, GatewayErrorCode.GATEWAY_AGENT_REVOKED,
                        "Token de agente revocado", "El token de agente ya no está activo.");
            }
            case UNVERIFIABLE -> {
                LOG.error("AGENT_UNVERIFIABLE reason=redis-read-failed");
                yield problems.withRetryAfter(exchange, GatewayErrorCode.SERVICE_UNAVAILABLE,
                        "No se pudo verificar el token de agente",
                        "Intentá nuevamente en unos segundos.", validator.retryAfter());
            }
        };
    }

    /**
     * Runs after Security and SessionGuard but before every GlobalFilter.
     *
     * @return order 5, between session verification and correlation logging
     */
    @Override
    public int getOrder() {
        return ORDER;
    }
}
