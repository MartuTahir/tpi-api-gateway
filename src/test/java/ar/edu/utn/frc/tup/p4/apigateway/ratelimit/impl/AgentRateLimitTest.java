package ar.edu.utn.frc.tup.p4.apigateway.ratelimit.impl;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.RateLimitProperties;
import ar.edu.utn.frc.tup.p4.apigateway.constants.IdentityHeaders;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.server.PathContainer;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.util.pattern.PathPatternParser;

import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

class AgentRateLimitTest {

    private static final String EXCHANGE_PATH = "/api/users/public/auth/agent-tokens/exchange";

    @Test
    void the_agent_key_is_the_professor_id_with_its_own_prefix() {
        PrincipalRateLimitKeyResolver resolver =
                new PrincipalRateLimitKeyResolver(new RateLimitProperties(true, List.of(), List.of()));
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/course/course-cohorts")
                .header(IdentityHeaders.USER_ID, "prof-1"));

        assertThat(resolver.resolve(exchange, "AGENT")).isEqualTo("agent:prof-1");
        assertThat(resolver.resolve(exchange, "USER")).isEqualTo("user:prof-1");
    }

    @Test
    void the_exchange_route_has_its_own_ip_bucket_declared_before_the_broad_auth_wildcard() {
        YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("application.yml"));
        Properties flat = yaml.getObject();
        List<String> paths = new ArrayList<>();
        for (int i = 0; flat.containsKey("gateway.rate-limit.expensive-routes[" + i + "].path"); i++) {
            paths.add(flat.getProperty("gateway.rate-limit.expensive-routes[" + i + "].path"));
        }

        int exchange = paths.indexOf(EXCHANGE_PATH);
        int wildcard = paths.indexOf("/api/users/public/auth/**");
        assertThat(exchange).as("exchange entry exists").isGreaterThanOrEqualTo(0);
        assertThat(exchange).as("first match wins: the exchange entry must come first").isLessThan(wildcard);
        assertThat(flat.getProperty("gateway.rate-limit.expensive-routes[" + exchange + "].key")).isEqualTo("IP");
        assertThat(flat.getProperty("gateway.rate-limit.expensive-routes[" + exchange + "].capacity"))
                .isEqualTo("${RATE_LIMIT_AGENT_EXCHANGE_CAPACITY:120}");
        assertThat(flat.getProperty("gateway.rate-limit.expensive-routes[" + exchange + "].refill-per-minute"))
                .isEqualTo("${RATE_LIMIT_AGENT_EXCHANGE_REFILL:120}");
        assertThat(PathPatternParser.defaultInstance.parse(paths.get(exchange))
                .matches(PathContainer.parsePath(EXCHANGE_PATH))).isTrue();
    }
}
