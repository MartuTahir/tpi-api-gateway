package ar.edu.utn.frc.tup.p4.apigateway.support;

import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.env.MockEnvironment;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;

/**
 * The prod profile as Spring layers it, for unit tests: {@code application-prod.yml}
 * on top of {@code application.yml}, with no environment variables.
 * MockEnvironment reads no system variables, so the result does not depend on
 * the machine running the test; a test sets the variables it needs with
 * {@code setProperty}, which sits between the two files.
 */
public final class ProdProfileEnvironment {

    private ProdProfileEnvironment() {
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
