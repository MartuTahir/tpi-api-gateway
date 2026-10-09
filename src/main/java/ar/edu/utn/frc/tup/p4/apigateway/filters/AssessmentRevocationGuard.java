package ar.edu.utn.frc.tup.p4.apigateway.filters;

import ar.edu.utn.frc.tup.p4.apigateway.constants.ErrorTypes;
import ar.edu.utn.frc.tup.p4.apigateway.constants.PrincipalType;
import ar.edu.utn.frc.tup.p4.apigateway.security.AssessmentTokenShapeValidator;
import ar.edu.utn.frc.tup.p4.apigateway.security.AssessmentValidator;
import ar.edu.utn.frc.tup.p4.apigateway.security.CookieOrHeaderBearerConverter;
import ar.edu.utn.frc.tup.p4.apigateway.routing.PublicRouteMatcher;
import ar.edu.utn.frc.tup.p4.apigateway.web.ProblemDetails;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.http.HttpStatus;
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
 * Checks assessment revocation before routing and outside route resilience
 * filters.
 */
@Component
public class AssessmentRevocationGuard implements WebFilter, Ordered {

    /** Logger for assessment admission results. */
    private static final Logger LOG = LoggerFactory.getLogger(AssessmentRevocationGuard.class);
    /** Position after session validation and before gateway routing filters. */
    private static final int ORDER = 5;

    /** Validates the uncached assessment state. */
    private final AssessmentValidator validator;
    /** Identifies public routes that bypass private identity checks. */
    private final PublicRouteMatcher publicRoutes;

    /**
     * Creates the order-5 assessment guard.
     *
     * @param assessmentValidator uncached Redis state validator
     * @param routeMatcher public route matcher shared with other guards
     */
    public AssessmentRevocationGuard(AssessmentValidator assessmentValidator,
                                     PublicRouteMatcher routeMatcher) {
        this.validator = assessmentValidator;
        this.publicRoutes = routeMatcher;
    }

    /**
     * Validates the assessment shape and its current Redis key before routing.
     *
     * @param exchange current web exchange
     * @param chain next WebFilter
     * @return request processing result
     */
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        if (publicRoutes.isPublic(exchange.getRequest().getPath().value())) {
            return chain.filter(exchange);
        }

        return ReactiveSecurityContextHolder.getContext()
                .map(SecurityContext::getAuthentication)
                .filter(Authentication::isAuthenticated)
                .map(Authentication::getPrincipal)
                .filter(Jwt.class::isInstance)
                .map(Jwt.class::cast)
                .filter(jwt -> PrincipalType.ASSESSMENT.matches(jwt.getClaimAsString("type")))
                .map(jwt -> AssessmentTokenShapeValidator.validate(jwt,
                        exchange.getAttribute(CookieOrHeaderBearerConverter.ATTR_CHANNEL)))
                .map(Optional::of)
                .defaultIfEmpty(Optional.empty())
                .flatMap(maybe -> {
                    if (maybe.isEmpty()) {
                        return chain.filter(exchange);
                    }
                    AssessmentTokenShapeValidator.Result result = maybe.get();
                    if (!result.valid()) {
                        LOG.warn("ASSESSMENT_REJECTED reason={}", result.reason());
                        return ProblemDetails.write(exchange, HttpStatus.UNAUTHORIZED,
                                ErrorTypes.NOT_AUTHENTICATED, "No autenticado",
                                "El token del intento no es válido.");
                    }
                    return validator.verify(result.claims().attemptId())
                            .flatMap(decision -> handleDecision(exchange, chain, decision));
                });
    }

    private Mono<Void> handleDecision(ServerWebExchange exchange, WebFilterChain chain,
                                      AssessmentValidator.Decision decision) {
        return switch (decision) {
            case ACTIVE -> chain.filter(exchange);
            case REVOKED -> {
                LOG.info("ASSESSMENT_REJECTED reason=attempt-key-absent");
                yield ProblemDetails.write(exchange, HttpStatus.UNAUTHORIZED,
                        ErrorTypes.ASSESSMENT_REVOKED, "Intento revocado",
                        "El intento ya no está activo.");
            }
            case UNVERIFIABLE -> {
                LOG.error("ASSESSMENT_UNVERIFIABLE reason=redis-read-failed");
                yield ProblemDetails.withRetryAfter(exchange, HttpStatus.SERVICE_UNAVAILABLE,
                        ErrorTypes.SERVICE_UNAVAILABLE, "No se pudo verificar el intento",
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
