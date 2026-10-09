package ar.edu.utn.frc.tup.p4.apigateway.routing;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.RateLimitProperties;
import org.junit.jupiter.api.Test;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ClientAddressResolverTest {

    @Test
    void untrusted_peer_cannot_replace_its_address_with_forwarding_headers() throws Exception {
        ClientAddressResolver resolver = new ClientAddressResolver(
                new RateLimitProperties(true, List.of(), List.of("127.0.0.1/32")));
        MockServerHttpRequest request = MockServerHttpRequest.get("/")
                .remoteAddress(new InetSocketAddress(InetAddress.getByName("192.0.2.9"), 8080))
                .header("X-Real-IP", "198.51.100.8")
                .header("X-Forwarded-For", "198.51.100.7")
                .build();

        assertThat(resolver.resolve(MockServerWebExchange.from(request))).isEqualTo("192.0.2.9");
    }

    @Test
    void trusted_proxy_chain_uses_the_rightmost_untrusted_valid_literal() throws Exception {
        ClientAddressResolver resolver = new ClientAddressResolver(
                new RateLimitProperties(true, List.of(), List.of("127.0.0.0/8")));
        MockServerHttpRequest request = MockServerHttpRequest.get("/")
                .remoteAddress(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 8080))
                .header("X-Forwarded-For", "198.51.100.99, 203.0.113.24, 127.0.0.2")
                .build();

        assertThat(resolver.resolve(MockServerWebExchange.from(request))).isEqualTo("203.0.113.24");
    }

    @Test
    void trusted_x_real_ip_is_used_only_when_it_is_a_valid_literal() throws Exception {
        ClientAddressResolver resolver = new ClientAddressResolver(
                new RateLimitProperties(true, List.of(), List.of("127.0.0.1/32")));
        MockServerHttpRequest request = MockServerHttpRequest.get("/")
                .remoteAddress(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 8080))
                .header("X-Real-IP", "not-an-address")
                .header("X-Forwarded-For", "192.0.2.11")
                .build();

        assertThat(resolver.resolve(MockServerWebExchange.from(request))).isEqualTo("192.0.2.11");
    }
}
