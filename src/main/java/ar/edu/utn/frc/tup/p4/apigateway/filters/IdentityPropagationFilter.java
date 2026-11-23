package ar.edu.utn.frc.tup.p4.apigateway.filters;

import ar.edu.utn.frc.tup.p4.apigateway.constants.IdentityHeaders;
import ar.edu.utn.frc.tup.p4.apigateway.constants.PrincipalType;
import ar.edu.utn.frc.tup.p4.apigateway.security.CookieOrHeaderBearerConverter;
import ar.edu.utn.frc.tup.p4.apigateway.security.PrincipalContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;


/**
 * Pipeline step 8 - @Order(70). Strips the reserved identity headers,
 * then injects the set derived only from the validated Jwt — never from the
 * incoming request itself.
 */
@Component
// A stateless filter: there is nothing to initialise, so PMD asking for an
// explicit constructor cannot be satisfied — an empty one trips
// UnnecessaryConstructor instead.
@SuppressWarnings("PMD.AtLeastOneConstructor")
public class IdentityPropagationFilter implements GlobalFilter, Ordered {

    // THE ORDER OF THE TWO OPERATIONS IS PART OF THE CONTRACT:
    //   1. FIRST strip the reserved headers, wherever they came from.
    //      ALWAYS - public routes included, where there is no token to inject.
    //   2. THEN inject the set derived ONLY from the validated Jwt.
    //
    // Inverting this, or skipping the strip on public routes, and anyone is
    // ADMIN by sending a header.

    /** Position of this filter in the gateway pipeline. */
    public static final int ORDER = 70;

    /** Logger for the on-behalf-of audit trail (DEC-10). */
    private static final Logger LOG = LoggerFactory.getLogger(IdentityPropagationFilter.class);

    /**
     * Strips the reserved identity headers and, when a validated Jwt is
     * present, injects the identity headers derived from it.
     *
     * @param exchange the current server exchange
     * @param chain the rest of the filter chain
     * @return the completion of the request handling
     */
    @Override
    @SuppressWarnings("PMD.CognitiveComplexity")
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        Jwt jwt = exchange.getAttribute(PrivateRouteGuard.ATTR_JWT);

        ServerWebExchange mutated = exchange.mutate().request(r -> {
            // STEP 1 - always strip. Anti-spoofing.
            r.headers(h -> {
                IdentityHeaders.RESERVED.forEach(h::remove);
                // Only the gateway needs the session namespace (to pick the access cookie).
                h.remove(CookieOrHeaderBearerConverter.NAMESPACE_HEADER);
            });

            // STEP 2 - inject only values derived from a validated identity.
            if (jwt == null) {
                return;
            }

            PrincipalContext principal = PrincipalContext.from(jwt);
            // An agent is presented to the services as a person (the services
            // know three kinds of principal); X-Agent-* tells them it is an agent.
            r.header(IdentityHeaders.PRINCIPAL_TYPE,
                    principal.type() == PrincipalType.AGENT
                            ? PrincipalType.USER.claim() : principal.type().claim());

            switch (principal.type()) {
                case USER -> {
                    r.header(IdentityHeaders.USER_ID, principal.subject());
                    r.header(IdentityHeaders.USER_ROLES, principal.rolesHeader());
                    r.header(IdentityHeaders.SESSION_ID, principal.sid());
                    String organizationId = jwt.getClaimAsString("org_id");
                    if (organizationId != null && !organizationId.isBlank()) {
                        String canonical = OrganizationIds.canonical(organizationId);
                        r.header(IdentityHeaders.ORGANIZATION_ID, canonical != null ? canonical : organizationId);
                    }
                }
                case SERVICE -> {
                    r.header(IdentityHeaders.SERVICE_ID, principal.subject());
                    r.header(IdentityHeaders.SERVICE_SCOPES, principal.scopesHeader());
                    String organizationId = OrganizationIds.canonical(jwt.getClaims().get("org_id"));
                    if (organizationId != null) {
                        r.header(IdentityHeaders.ORGANIZATION_ID, organizationId);
                    }
                    if (principal.onBehalfOf() != null && !principal.onBehalfOf().isBlank()) {
                        // The signed service-token claim is the only accepted
                        // source for this actor header. A client-supplied value
                        // was stripped above, including on public routes.
                        r.header(IdentityHeaders.DELEGATED_USER, principal.onBehalfOf());
                        LOG.info("ON_BEHALF_OF service={} actor={} path={}",
                                principal.subject(), principal.onBehalfOf(),
                                exchange.getRequest().getPath().value());
                    }
                }
                case AGENT -> {
                    r.header(IdentityHeaders.USER_ID, principal.subject());
                    r.header(IdentityHeaders.USER_ROLES, principal.rolesHeader());
                    r.header(IdentityHeaders.ORGANIZATION_ID,
                            OrganizationIds.canonical(jwt.getClaims().get("org_id")));
                    r.header(IdentityHeaders.AGENT_CLIENT_ID, principal.clientId());
                    r.header(IdentityHeaders.AGENT_SCOPES, principal.agentScopesHeader());
                }
                case ASSESSMENT -> {
                    r.header(IdentityHeaders.ATTEMPT_ID, principal.attemptId());
                    r.header(IdentityHeaders.ASSESSMENT_SCOPES,
                            principal.assessmentScopesHeader());
                }
                default -> throw new IllegalStateException("Unsupported principal type");
            }
            // The original Authorization is NOT touched: forwarded as is (DEC-03).
            // Since the "Sesion en Cookies" cutover (decision 3), this only ever
            // has something to forward for service and assessment tokens: a
            // person token is rejected unless it arrived via the fu_at cookie,
            // which never populates Authorization on the incoming request.
        }).build();

        return chain.filter(mutated);
    }

    /**
     * @return {@value #ORDER}, this filter's position in the gateway pipeline
     */
    @Override
    public int getOrder() {
        return ORDER;
    }
}
