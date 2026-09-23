package ar.edu.utn.frc.tup.p4.apigateway.ratelimit.impl;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.RateLimitProperties;
import ar.edu.utn.frc.tup.p4.apigateway.constants.IdentityHeaders;
import ar.edu.utn.frc.tup.p4.apigateway.ratelimit.RateLimitKeyResolver;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;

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

    // DEC-24 - the real IP comes from the hop headers, and only if the
    // previous hop is a trusted proxy. Taking plain getRemoteAddress()
    // behind a load balancer ALWAYS gives the balancer's IP: the limiter
    // would treat the whole internet as a single client. And trusting the
    // header without checking the proxy lets anyone invent an IP per
    // request and evade the limit.
    //
    // Checking the proxy is necessary and NOT sufficient, which is the bug
    // this class used to have. The two headers nginx sends are not equally
    // trustworthy:
    //
    //   X-Real-IP        $remote_addr               SET     - overwrites
    //                                                whatever the client
    //                                                sent.
    //   X-Forwarded-For  $proxy_add_x_forwarded_for APPENDS - the client's
    //                                                value survives, and
    //                                                FIRST.
    //
    // So X-Forwarded-For[0] is a value the CLIENT chose, even behind a
    // perfectly trustworthy proxy. Reading it gave a fresh bucket per
    // request to anyone who sent a different invented IP each time, which
    // silently deleted the limit on /registration/** - the one route whose
    // only protection it is, because it sends mail without authentication.

    /** Number of parts a CIDR notation (address/prefix) splits into. */
    private static final int CIDR_PARTS_COUNT = 2;

    /** Bits in one octet, used to convert a prefix length into full octets. */
    private static final int BITS_PER_OCTET = 8;

    /** Mask to read a single byte as an unsigned value. */
    private static final int BYTE_MASK = 0xFF;

    /** Trusted-proxy CIDRs and header allowlist used to resolve the real IP. */
    private final RateLimitProperties props;

    /**
     * Creates the resolver.
     *
     * @param rateLimitProperties trusted-proxy configuration
     */
    public PrincipalRateLimitKeyResolver(RateLimitProperties rateLimitProperties) {
        this.props = rateLimitProperties;
    }

    /** Builds the rate-limit key: {@code user:}/{@code service:} for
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
            default        -> "ip:"      + realIp(exchange);
        };
    }

    private String realIp(ServerWebExchange exchange) {
        InetSocketAddress remote = exchange.getRequest().getRemoteAddress();
        String direct = remote == null || remote.getAddress() == null
                ? "unknown" : remote.getAddress().getHostAddress();

        // Nobody but a trusted hop gets to tell us who the client is. Without
        // this, anyone reaching the gateway directly invents their own IP.
        if (!isTrustedProxy(direct)) {
            return direct;
        }

        HttpHeaders headers = exchange.getRequest().getHeaders();

        String realIp = lastValueOf(headers, "X-Real-IP");
        if (realIp != null) {
            return realIp;
        }

        return rightmostUntrustedHop(headers, direct);
    }

    /** The LAST value, not first: each proxy replaces the previous one, so
     * the last is the NEAREST proxy's write; a first-only value came from
     * the client.
     * @param headers the incoming request headers
     * @param name the header to read
     * @return the last non-blank value, or {@code null} if there is none */
    private String lastValueOf(HttpHeaders headers, String name) {
        // The LAST value, not the first: each proxy that sets this header
        // replaces the previous one, so the last is the one the NEAREST
        // proxy wrote. A first value can only be there because it was
        // never overwritten - i.e. it came from the client.
        List<String> values = headers.getOrEmpty(name);
        for (int i = values.size() - 1; i >= 0; i--) {
            String value = values.get(i).trim();
            if (!value.isEmpty()) {
                return value;
            }
        }
        return null;
    }

    /**
     * Fallback when the proxy omits X-Real-IP: reads the chain from the RIGHT,
     * skipping trusted hops, since walking left-to-right let clients evade it.
     *
     * @param headers the incoming request headers
     * @param direct the address the nearest hop was observed from
     * @return the client IP to key the limiter on
     */
    private String rightmostUntrustedHop(HttpHeaders headers, String direct) {
        // Fallback for a deployment whose proxy does not set X-Real-IP:
        // read the chain from the RIGHT, skipping hops that are themselves
        // trusted proxies.
        //
        // The rightmost entry is the peer the nearest proxy actually
        // observed, so it is the only one no client can choose; everything
        // to its left is hearsay copied from a header. Walking
        // left-to-right is what made the limit evadable.
        List<String> chains = headers.getOrEmpty("X-Forwarded-For");
        if (chains.isEmpty()) {
            return direct;
        }
        String[] hops = String.join(",", chains).split(",");
        for (int i = hops.length - 1; i >= 0; i--) {
            String hop = hops[i].trim();
            if (!hop.isEmpty() && !isTrustedProxy(hop)) {
                return hop;
            }
        }
        // Every hop is a trusted proxy: there is no client address to extract.
        return direct;
    }

    private boolean isTrustedProxy(String ip) {
        // In the tests the previous hop is 127.0.0.1, which is on the list.
        return props.trustedProxies() != null
                && props.trustedProxies().stream().anyMatch(cidr -> matches(ip, cidr));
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
        // Real prefix comparison, at bit level: it works for /20, /22,
        // /27, IPv6 and any mask, not only multiples of 8. The previous
        // version compared whole octets (bits / 8), so the default
        // 172.16.0.0/12 behaved as a /8: any 172.x.x.x counted as a
        // trusted proxy. Malformed CIDR or IP -> not trusted (fail-closed:
        // X-Forwarded-For is ignored).
        try {
            String[] parts = cidr.split("/");
            if (parts.length != CIDR_PARTS_COUNT) {
                return false;
            }
            int bits = Integer.parseInt(parts[1].trim());
            byte[] network = InetAddress.getByName(parts[0].trim()).getAddress();
            byte[] address = InetAddress.getByName(ip.trim()).getAddress();
            if (network.length != address.length || bits < 0 || bits > network.length * BITS_PER_OCTET) {
                return false;
            }
            int fullOctets = bits / BITS_PER_OCTET;
            for (int i = 0; i < fullOctets; i++) {
                if (network[i] != address[i]) {
                    return false;
                }
            }
            int remainder = bits % BITS_PER_OCTET;
            if (remainder > 0) {
                int mask = (BYTE_MASK << (BITS_PER_OCTET - remainder)) & BYTE_MASK;
                if (((network[fullOctets] & BYTE_MASK) & mask) != ((address[fullOctets] & BYTE_MASK) & mask)) {
                    return false;
                }
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private String header(ServerWebExchange exchange, String name) {
        String v = exchange.getRequest().getHeaders().getFirst(name);
        return v == null ? "unknown" : v;
    }
}
