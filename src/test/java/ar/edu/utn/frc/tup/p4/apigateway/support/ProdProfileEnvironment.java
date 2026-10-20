package ar.edu.utn.frc.tup.p4.apigateway.support;

import org.junit.jupiter.params.provider.Arguments;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.env.MockEnvironment;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.stream.Stream;

/**
 * The prod profile as Spring layers it, for unit tests: {@code application-prod.yml}
 * on top of {@code application.yml}, with no environment variables.
 * MockEnvironment reads no system variables, so the result does not depend on
 * the machine running the test; a test sets the variables it needs with
 * {@code setProperty}, which sits between the two files.
 */
public final class ProdProfileEnvironment {

    /**
     * A deployment-owned key of the prod profile, the variable that fills it and
     * a valid value for tests.
     *
     * @param key property name
     * @param variable environment variable behind it
     * @param sample a value that passes the guard
     */
    public record RequiredVariable(String key, String variable, String sample) {
    }

    /** The only place tests list the required keys; the guard's own list is checked against it. */
    public static final List<RequiredVariable> REQUIRED = List.of(
            new RequiredVariable("spring.data.redis.host", "REDIS_HOST", "redis"),
            new RequiredVariable("spring.security.oauth2.resourceserver.jwt.jwk-set-uri", "JWKS_URI",
                    "http://users-service:8082/.well-known/jwks.json"),
            new RequiredVariable("eureka.client.service-url.defaultZone", "EUREKA_URL",
                    "http://discovery-service:8761/eureka/"),
            new RequiredVariable("gateway.routing.allowlist", "GATEWAY_ALLOWLIST",
                    "users-service,course-service"));

    private ProdProfileEnvironment() {
    }

    /** @return each required key with its variable, for a parameterized test */
    public static Stream<Arguments> required() {
        return REQUIRED.stream().map(entry -> Arguments.of(entry.key(), entry.variable()));
    }

    /**
     * Sets every required variable except one.
     *
     * @param env environment to fill
     * @param skipped variable to leave unset, or an empty string for none
     * @return the same environment
     */
    public static MockEnvironment withAllVariablesExcept(MockEnvironment env, String skipped) {
        for (RequiredVariable entry : REQUIRED) {
            if (!entry.variable().equals(skipped)) {
                env.setProperty(entry.variable(), entry.sample());
            }
        }
        return env;
    }

    /** @return a fresh environment with the prod profile active and no variables */
    public static MockEnvironment load() {
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("prod");
        for (PropertySource<?> source : prodFile()) {
            env.getPropertySources().addFirst(source);
        }
        for (PropertySource<?> source : yaml("base", "application.yml")) {
            env.getPropertySources().addLast(source);
        }
        return env;
    }

    /** @return the documents of {@code application-prod.yml}, with their raw values */
    public static List<EnumerablePropertySource<?>> prodFile() {
        return yaml("prod", "application-prod.yml").stream()
                .<EnumerablePropertySource<?>>map(source -> (EnumerablePropertySource<?>) source)
                .toList();
    }

    private static List<PropertySource<?>> yaml(String name, String resource) {
        try {
            return new YamlPropertySourceLoader().load(name, new ClassPathResource(resource));
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read " + resource, e);
        }
    }
}
