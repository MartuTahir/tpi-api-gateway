package ar.edu.utn.frc.tup.p4.apigateway.filters;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.RateLimitProperties;
import ar.edu.utn.frc.tup.p4.apigateway.ratelimit.RateLimitKeyResolver;
import ar.edu.utn.frc.tup.p4.apigateway.ratelimit.TokenBucket;
import ar.edu.utn.frc.tup.p4.apigateway.web.ProblemWriter;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.server.PathContainer;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.util.pattern.PathPatternParser;
import reactor.core.publisher.Mono;

import java.net.URI;
import java.time.Clock;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RateLimitPathTest {

    private static final String ENDPOINT = "/api/users/public/invitations/register";

    @ParameterizedTest
    @CsvSource({
            "/api/users/public/invitations%2Fregister, false",
            "/api/users/public/invitations/%2e%2e/register, false",
            "/api/users/public/invitations/%72egister, true",
            "/api/users/public/invitations/register;x=1, true",
            "/api/users/public/invitations//register, true",
            "/api/users/public/invitations/register/, true"
    })
    void decoded_segments_remain_atomic_when_selecting_an_endpoint_bucket(String path, boolean strict) {
        TokenBucket bucket = mock(TokenBucket.class);
        RateLimitKeyResolver resolver = mock(RateLimitKeyResolver.class);
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.method(org.springframework.http.HttpMethod.POST, URI.create(path)).build());
        when(resolver.resolve(exchange, "IP")).thenReturn("client");
        when(bucket.consume(anyString(), anyInt(), anyInt())).thenReturn(true);
        var properties = new RateLimitProperties(true, List.of(
                new RateLimitProperties.ExpensiveRoute(ENDPOINT, "IP", 10, 10),
                new RateLimitProperties.ExpensiveRoute("/api/users/**", "IP", 100, 100)), List.of());
        new RateLimitFilter(properties, resolver, bucket, new ProblemWriter(Clock.systemUTC())).filter(exchange, ignored -> Mono.empty()).block();
        int capacity = strict ? 10 : 100;
        verify(bucket).consume((strict ? ENDPOINT : "/api/users/**") + "|client", capacity, capacity);

        if (path.contains("%2F") || path.contains("%2e%2e")) {
            assertThat(PathPatternParser.defaultInstance.parse(ENDPOINT).matches(PathContainer.parsePath(path)))
                    .as("router does not split encoded separators or resolve dot segments").isFalse();
        }
    }
}
