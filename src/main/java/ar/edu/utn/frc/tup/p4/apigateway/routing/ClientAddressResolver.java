package ar.edu.utn.frc.tup.p4.apigateway.routing;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.RateLimitProperties;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Resolves caller addresses from trusted ingress using the gateway's rate
 * limit proxy policy.
 */
@Component
@SuppressWarnings("PMD.GodClass")
public class ClientAddressResolver {

    /** Number of pieces in an IPv4 address. */
    private static final int IPV4_PARTS = 4;

    /** Number of bits in one address byte. */
    private static final int BITS_PER_OCTET = 8;

    /** Number of components in a CIDR value. */
    private static final int CIDR_COMPONENTS = 2;

    /** Unsigned byte mask. */
    private static final int BYTE_MASK = 0xFF;
    /** Accepted hexadecimal characters for IPv6 literals. */
    private static final Pattern IPV6_LITERAL = Pattern.compile("[0-9a-fA-F:.]+");
    /** Decimal digits in one IPv4 octet. */
    private static final Pattern IPV4_OCTET = Pattern.compile("[0-9]+");

    /** Trusted proxy ranges shared with per-IP rate limiting. */
    private final List<CidrRange> trustedProxyRanges;

    /**
     * Creates the resolver using the configured trusted proxies.
     *
     * @param rateLimitProperties configured proxy CIDRs
     */
    public ClientAddressResolver(RateLimitProperties rateLimitProperties) {
        this.trustedProxyRanges = new ArrayList<>();
        if (rateLimitProperties.trustedProxies() != null) {
            for (String cidr : rateLimitProperties.trustedProxies()) {
                CidrRange range = parseCidr(cidr);
                if (range != null) {
                    trustedProxyRanges.add(range);
                }
            }
        }
    }

    /**
     * Returns the caller address, preferring trusted-proxy X-Real-IP.
     *
     * @param exchange request whose peer and forwarding headers are inspected
     * @return a canonical IP literal, or {@code unknown} when the peer is unavailable
     */
    public String resolve(ServerWebExchange exchange) {
        InetSocketAddress remote = exchange.getRequest().getRemoteAddress();
        String direct = remote == null || remote.getAddress() == null
                ? "unknown" : remote.getAddress().getHostAddress();
        if (!isTrustedProxy(direct)) {
            return direct;
        }

        HttpHeaders headers = exchange.getRequest().getHeaders();
        String realIp = lastLiteral(headers, "X-Real-IP");
        if (realIp != null) {
            return realIp;
        }
        return rightmostUntrustedHop(headers, direct);
    }

    private String lastLiteral(HttpHeaders headers, String name) {
        List<String> values = headers.getOrEmpty(name);
        for (int index = values.size() - 1; index >= 0; index--) {
            String literal = canonicalLiteral(values.get(index));
            if (literal != null) {
                return literal;
            }
        }
        return null;
    }

    private String rightmostUntrustedHop(HttpHeaders headers, String direct) {
        String[] hops = String.join(",", headers.getOrEmpty("X-Forwarded-For")).split(",");
        for (int index = hops.length - 1; index >= 0; index--) {
            String address = canonicalLiteral(hops[index]);
            if (address != null && !isTrustedProxy(address)) {
                return address;
            }
        }
        return direct;
    }

    private boolean isTrustedProxy(String address) {
        byte[] addressBytes = addressBytes(address);
        return addressBytes.length > 0 && trustedProxyRanges.stream().anyMatch(range -> range.matches(addressBytes));
    }

    /**
     * Compares an address to a CIDR without resolving host names.
     *
     * @param ip address literal to check
     * @param cidr network and prefix length
     * @return whether the literal belongs to the network
     */
    public boolean matches(String ip, String cidr) {
        CidrRange range = parseCidr(cidr);
        byte[] address = addressBytes(ip);
        return range != null && address.length > 0 && range.matches(address);
    }

    private CidrRange parseCidr(String cidr) {
        try {
            if (cidr == null) {
                return null;
            }
            String[] parts = cidr.split("/");
            if (parts.length != CIDR_COMPONENTS) {
                return null;
            }
            byte[] network = addressBytes(parts[0]);
            int bits = Integer.parseInt(parts[1].trim());
            if (network.length == 0 || bits < 0 || bits > network.length * BITS_PER_OCTET) {
                return null;
            }
            return new CidrRange(network, bits);
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    private static boolean matches(byte[] network, int bits, byte[] address) {
        if (network.length != address.length) {
            return false;
        }
        int fullOctets = bits / BITS_PER_OCTET;
        for (int index = 0; index < fullOctets; index++) {
            if (network[index] != address[index]) {
                return false;
            }
        }
        int remainder = bits % BITS_PER_OCTET;
        if (remainder > 0) {
            int mask = (BYTE_MASK << (BITS_PER_OCTET - remainder)) & BYTE_MASK;
            if (((network[fullOctets] & BYTE_MASK) & mask)
                    != ((address[fullOctets] & BYTE_MASK) & mask)) {
                return false;
            }
        }
        return true;
    }

    private String canonicalLiteral(String value) {
        byte[] bytes = addressBytes(value);
        if (bytes.length == 0) {
            return null;
        }
        try {
            return InetAddress.getByAddress(bytes).getHostAddress();
        } catch (Exception exception) {
            return null;
        }
    }

    private byte[] addressBytes(String value) {
        String candidate = value == null ? "" : value.trim();
        if (isIpv4Literal(candidate)) {
            String[] octets = candidate.split("\\.");
            byte[] bytes = new byte[IPV4_PARTS];
            try {
                for (int index = 0; index < IPV4_PARTS; index++) {
                    int octet = Integer.parseInt(octets[index]);
                    if (octet > BYTE_MASK) {
                        return new byte[0];
                    }
                    bytes[index] = (byte) octet;
                }
            } catch (NumberFormatException exception) {
                return new byte[0];
            }
            return bytes;
        }
        if (candidate.indexOf(':') < 0 || !IPV6_LITERAL.matcher(candidate).matches()) {
            return new byte[0];
        }
        try {
            return InetAddress.getByName(candidate).getAddress();
        } catch (Exception exception) {
            return new byte[0];
        }
    }

    private boolean isIpv4Literal(String value) {
        String[] parts = value.split("\\.", -1);
        if (parts.length != IPV4_PARTS) {
            return false;
        }
        for (String part : parts) {
            if (part.isEmpty() || !IPV4_OCTET.matcher(part).matches()) {
                return false;
            }
        }
        return true;
    }

    private record CidrRange(byte[] network, int prefixLength) {
        private boolean matches(byte[] address) {
            return ClientAddressResolver.matches(network, prefixLength, address);
        }
    }
}
