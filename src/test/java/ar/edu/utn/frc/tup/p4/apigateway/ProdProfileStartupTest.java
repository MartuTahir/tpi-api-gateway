package ar.edu.utn.frc.tup.p4.apigateway;

import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.core.env.StandardEnvironment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Acceptance criterion of Taiga 9828: with the prod profile and its variables
 * empty, the real application refuses to start and says which settings are
 * missing.
 *
 * <p>It does not extend {@code AbstractGatewayTest}: nothing has to be
 * reachable, because the guard fails during context refresh, before the
 * application beans are created.
 * A development fallback would make the context try to connect instead.
 */
class ProdProfileStartupTest {

    @Test
    void prod_with_blank_variables_does_not_start_and_names_the_missing_keys() {
        assertThatThrownBy(() -> new SpringApplicationBuilder(ApiGatewayApplication.class)
                .environment(environmentWithoutHostVariables())
                .profiles("prod")
                .web(WebApplicationType.NONE)
                .run("--REDIS_HOST=", "--JWKS_URI=", "--EUREKA_URL=", "--GATEWAY_ALLOWLIST=",
                        // Only matters if the guard ever disappears: no fixed port is taken.
                        "--server.port=0", "--management.server.port=0"))
                .satisfies(failure -> assertThat(rootMessage(failure))
                        .contains("The prod profile requires a non-blank value for")
                        .contains("spring.data.redis.host",
                                "spring.security.oauth2.resourceserver.jwt.jwk-set-uri",
                                "eureka.client.service-url.defaultZone",
                                "gateway.routing.allowlist"));
    }

    /**
     * An environment without the host's variables: a machine that exports, for
     * example, {@code SPRING_DATA_REDIS_HOST} would otherwise fill the key the
     * test expects to be missing, because environment variables outrank the
     * profile file. The blank command-line values then stand for an empty
     * deployment environment.
     */
    private static StandardEnvironment environmentWithoutHostVariables() {
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        return environment;
    }

    private static String rootMessage(Throwable failure) {
        Throwable root = failure;
        while (root.getCause() != null) {
            root = root.getCause();
        }
        return String.valueOf(root.getMessage());
    }
}
