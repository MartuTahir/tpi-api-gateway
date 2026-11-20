package ar.edu.utn.frc.tup.p4.apigateway.ratelimit.impl;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.RateLimitProperties;
import ar.edu.utn.frc.tup.p4.apigateway.constants.IdentityHeaders;
import ar.edu.utn.frc.tup.p4.apigateway.ratelimit.RateLimitKeyResolver;
import ar.edu.utn.frc.tup.p4.apigateway.routing.ClientAddressResolver;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;

/**
 * DEC-24 - the real IP comes from hop headers, only when the previous hop is
 * a trusted proxy; otherwise a client behind a load balancer could invent any
 * IP and evade the limit. {@code X-Real-IP} is SET by nginx, so the client's
 * value is lost; {@code X-Forwarded-For} APPENDS, so the client's own value
 * survives first. Reading it naively let an attacker rotate the leftmost
 * entry per request, silently disabling the limit on {@code /registration/**}.
 */
@Component
public class PrincipalRateLimitKeyResolver implements RateLimitKeyResolver {
    /** Shared trusted-proxy address policy. */
    private final ClientAddressResolver addressResolver;

    /**
     * Creates the production resolver shared with outbound header propagation.
     *
     * @param clientAddressResolver shared trusted-proxy resolver
     */
    @Autowired
    public PrincipalRateLimitKeyResolver(ClientAddressResolver clientAddressResolver) {
        this.addressResolver = clientAddressResolver;
    }

    /**
     * Creates the resolver.
     *
     * @param rateLimitProperties trusted-proxy configuration
     */
    public PrincipalRateLimitKeyResolver(RateLimitProperties rateLimitProperties) {
        this.addressResolver = new ClientAddressResolver(rateLimitProperties);
    }

    /** Builds the rate-limit key: {@code user:}/{@code service:}/{@code agent:} for
     * identified principals, {@code ip:} otherwise. Overriding must keep the
     * prefix scheme, since routes configure limits per prefix.
     * @param exchange the current request/response exchange
     * @param keyType which identity the caller wants keyed on
     * @return the bucket key to rate-limit on */
    @Override
    public String resolve(ServerWebExchange exchange, String keyType) {
        return switch (keyType) {
            case "USER"    -> "user:"    + header(exchange, IdentityHeaders.USER_ID);
            case "SERVICE" -> "service:" + header(exchange, IdentityHeaders.SERVICE_ID);
            case "AGENT"   -> "agent:"   + header(exchange, IdentityHeaders.USER_ID);
            default        -> "ip:"      + addressResolver.resolve(exchange);
        };
    }

    /**
     * Real prefix comparison, at bit level: works for /20, /22, /27, IPv6
     * and any mask (the old octet-only check treated /12 as /8). Malformed
     * CIDR or IP -> not trusted (fail-closed).
     * @param ip the address to test
     * @param cidr the CIDR range (address/prefix) to test against
     * @return {@code true} if {@code ip} falls inside {@code cidr}
     */
    boolean matches(String ip, String cidr) {
        return addressResolver.matches(ip, cidr);
    }

    private String header(ServerWebExchange exchange, String name) {
        String v = exchange.getRequest().getHeaders().getFirst(name);
        return v == null ? "unknown" : v;
    }
}
