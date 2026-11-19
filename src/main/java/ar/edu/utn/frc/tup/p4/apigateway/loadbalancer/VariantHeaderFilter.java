package ar.edu.utn.frc.tup.p4.apigateway.loadbalancer;

import ar.edu.utn.frc.tup.p4.apigateway.security.CookieOrHeaderBearerConverter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

import static org.springframework.cloud.gateway.support.ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR;

/**
 * Keeps the variant machinery honest. On every route that is not the variant
 * lane it removes {@code X-Tpi-Variant}, so a hinted request to a service
 * without a lane (the static jwks route, an excluded service) is plain stable
 * traffic. On the variant lane it keeps the header only when it is exactly one
 * line that follows {@link VariantGrammar}, and it removes the access-token
 * cookie so a selected variant never receives the caller's session credential.
 * Wired only while {@code gateway.variants.enabled=true}.
 */
@Component
@ConditionalOnProperty(prefix = "gateway.variants", name = "enabled", havingValue = "true")
// The Javadoc states the two behaviours of the filter: trimming it to six lines would drop the contract.
@SuppressWarnings({"PMD.AtLeastOneConstructor", "PMD.CommentSize"})
public class VariantHeaderFilter implements GlobalFilter, Ordered {

    /** After the bulkhead (90) and long before the load-balancer filter (10150). */
    public static final int ORDER = 95;

    /**
     * Sanitises the variant header and the access cookie, then continues the chain.
     *
     * @param exchange the current exchange
     * @param chain the rest of the filter chain
     * @return completion of the filtered exchange
     */
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        boolean lane = isVariantLane(exchange);
        List<String> values = exchange.getRequest().getHeaders().get(VariantServiceInstanceListSupplier.VARIANT_HEADER);
        if (values == null && !lane) {
            return chain.filter(exchange);
        }
        boolean keepHeader = lane && values != null && values.size() == 1
                && VariantGrammar.isValidList(values.get(0));
        ServerWebExchange sanitized = exchange.mutate().request(request -> request.headers(headers -> {
            if (!keepHeader) {
                headers.remove(VariantServiceInstanceListSupplier.VARIANT_HEADER);
            }
            if (lane) {
                removeAccessCookie(headers);
            }
        })).build();
        return chain.filter(sanitized);
    }

    /**
     * Runs after the bulkhead.
     *
     * @return {@link #ORDER}
     */
    @Override
    public int getOrder() {
        return ORDER;
    }

    /**
     * Tells whether the matched route is the variant lane.
     *
     * @param exchange the current exchange
     * @return {@code true} when the route metadata marks it as the variant lane
     */
    private static boolean isVariantLane(ServerWebExchange exchange) {
        Route route = exchange.getAttribute(GATEWAY_ROUTE_ATTR);
        return route != null && VariantLanes.VARIANT.equals(route.getMetadata().get(VariantLanes.METADATA_KEY));
    }

    /**
     * Removes the access-token cookie from every {@code Cookie} line and drops lines that become empty.
     *
     * @param headers the request headers, modified in place
     */
    static void removeAccessCookie(HttpHeaders headers) {
        List<String> cookies = headers.get(HttpHeaders.COOKIE);
        if (cookies == null) {
            return;
        }
        List<String> cleaned = cookies.stream()
                .map(VariantHeaderFilter::withoutAccessCookie)
                .filter(line -> !line.isBlank())
                .toList();
        headers.remove(HttpHeaders.COOKIE);
        cleaned.forEach(line -> headers.add(HttpHeaders.COOKIE, line));
    }

    /**
     * Removes both access-token pairs (organization and platform) from one {@code Cookie} line.
     *
     * @param cookieLine one {@code Cookie} header value
     * @return the same line without the access cookie, pairs joined by {@code "; "}
     */
    static String withoutAccessCookie(String cookieLine) {
        String organizationPrefix = CookieOrHeaderBearerConverter.ACCESS_COOKIE + "=";
        String platformPrefix = CookieOrHeaderBearerConverter.PLATFORM_ACCESS_COOKIE + "=";
        return Arrays.stream(cookieLine.split(";"))
                .map(String::trim)
                .filter(pair -> !pair.isEmpty() && !pair.startsWith(organizationPrefix)
                        && !pair.startsWith(platformPrefix))
                .collect(Collectors.joining("; "));
    }

}
