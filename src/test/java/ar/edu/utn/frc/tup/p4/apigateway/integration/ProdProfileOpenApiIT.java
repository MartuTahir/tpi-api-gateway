package ar.edu.utn.frc.tup.p4.apigateway.integration;

import ar.edu.utn.frc.tup.p4.apigateway.support.AbstractGatewayTest;
import ar.edu.utn.frc.tup.p4.apigateway.support.TokenFactory;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.connection.RedisPassword;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Acceptance criterion of Taiga 9828: with the prod profile and every required
 * setting supplied, the API documentation answers 404.
 *
 * <p>{@code SecurityConfig} keeps {@code permitAll} on {@code /api/docs/**}, so
 * a 404 there is the gateway saying "nothing here", not a 401 in disguise. The
 * same paths answer 200 in the default profile ({@code OpenApiIT}).
 *
 * <p>The required settings arrive through {@code @DynamicPropertySource}, which
 * outranks the host's environment variables, so the result does not depend on
 * the machine. {@code REDIS_PASSWORD} is pinned empty on purpose: it is the
 * production default, and this context talks to a Redis without a password.
 * Variant routing is on with the {@code *} hint, as in the deployed environment,
 * so the same single context also pins that every route, variant lanes
 * included, resolves through the load balancer.
 */
@ActiveProfiles("prod")
class ProdProfileOpenApiIT extends AbstractGatewayTest {

    @Autowired
    ReactiveStringRedisTemplate redis;

    @Autowired
    LettuceConnectionFactory connectionFactory;

    @Autowired
    Environment environment;

    @Autowired
    RouteLocator routeLocator;

    @DynamicPropertySource
    static void prodVariables(DynamicPropertyRegistry r) {
        // Required by the prod guard; never contacted, Eureka is off in the tests.
        r.add("eureka.client.service-url.defaultZone", () -> "http://discovery-service:8761/eureka/");
        r.add("REDIS_PASSWORD", () -> "");
        // As the deployed environment runs it, so the variant lanes are in the route table too.
        r.add("gateway.variants.enabled", () -> "true");
        r.add("gateway.variants.hints", () -> "*");
    }

    @Test
    void the_spec_answers_404() {
        assertNotFound("/api/docs/v3/api-docs");
        assertNotFound("/api/docs/v3/api-docs/swagger-config");
    }

    @Test
    void the_ui_and_its_assets_answer_404() {
        assertNotFound("/api/docs/ui");
        assertNotFound("/api/docs/swagger-ui/index.html");
        assertNotFound("/api/docs/swagger-ui/swagger-ui-bundle.js");
    }

    @Test
    void the_swagger_ui_webjar_is_not_served_even_to_a_signed_in_user() {
        // Spring Boot maps /webjars/** by itself, independently of springdoc. Anonymous
        // callers already get 401 (the path is not in any permitAll); before
        // spring.web.resources.add-mappings=false a valid token got the Swagger UI with 200.
        String webjar = "/webjars/swagger-ui/index.html";
        client.get().uri(webjar).exchange().expectStatus().isUnauthorized();
        client.get().uri(webjar).header("Authorization", "Bearer " + signedInToken())
                .exchange().expectStatus().isNotFound();
    }

    @Test
    void an_empty_redis_password_means_no_password_at_all() {
        // Spring Data turns the blank value into RedisPassword.none(), so Lettuce sends no
        // AUTH. Had it sent AUTH with an empty password, this Redis (no requirepass) would
        // reject it and the PING below would fail.
        assertThat(environment.getProperty("spring.data.redis.password")).isEmpty();
        assertThat(connectionFactory.getStandaloneConfiguration().getPassword()).isEqualTo(RedisPassword.none());
        assertThat(redis.execute(connection -> connection.ping()).blockFirst()).isEqualTo("PONG");
    }

    @Test
    void every_route_resolves_its_destination_through_the_load_balancer() {
        // The composite table the running gateway uses: allowlist routes with their variant
        // and assets lanes, assessment transport and the static JWKS route of application.yml.
        // An http://host:port destination would bypass discovery and only work on one machine.
        List<Route> routes = routeLocator.getRoutes().collectList().block();

        assertThat(routes).extracting(Route::getId)
                .contains("allowlist-users-service", "allowlist-users-service-public-assets",
                        "allowlist-course-service-variant", "jwks", "assessment-git");
        assertThat(routes).allSatisfy(route -> {
            assertThat(route.getUri().getScheme()).as("route %s", route.getId()).isEqualTo("lb");
            assertThat(route.getUri().getHost()).as("route %s", route.getId()).endsWith("-service");
            assertThat(route.getUri().getPort()).as("route %s carries no port", route.getId()).isEqualTo(-1);
        });
    }

    private void assertNotFound(String path) {
        client.get().uri(path).exchange().expectStatus().isNotFound();
        client.get().uri(path).header("Authorization", "Bearer " + signedInToken())
                .exchange().expectStatus().isNotFound();
    }

    /** A token whose session is current under the per-session key of users 2.1.0. */
    private String signedInToken() {
        UUID user = UUID.randomUUID();
        String sid = UUID.randomUUID().toString();
        redis.opsForValue().set(sessionKey(user) + ":" + sid, sid).block();
        return TokenFactory.person(user, sid);
    }
}
