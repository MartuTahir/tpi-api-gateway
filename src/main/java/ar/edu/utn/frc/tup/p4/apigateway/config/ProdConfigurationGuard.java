package ar.edu.utn.frc.tup.p4.apigateway.config;

import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.context.EnvironmentAware;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Refuses to start the {@code prod} profile with development settings.
 *
 * <p>{@code application-prod.yml} declares the deployment-owned keys as
 * {@code ${VAR}} with no default, but that alone does not stop the gateway: a
 * variable set to an empty string resolves to {@code ""}, and an unresolved
 * placeholder can survive as literal text. Both would let it come up pointing
 * at nothing. The check also refuses an override that switches the API docs
 * back on, since production must answer 404 there. It runs before any bean is
 * created, reports every problem at once and never prints a value.
 *
 * <p>Variant routing is deliberately left alone: the deployed environment
 * enables it with the {@code *} hint on purpose.
 */
@Component
@Profile("prod")
// The environment arrives through setEnvironment, so there is no constructor to write.
@SuppressWarnings({"PMD.CommentSize", "PMD.AtLeastOneConstructor"})
public final class ProdConfigurationGuard implements BeanFactoryPostProcessor, EnvironmentAware {

    /** Settings that must be supplied by the deployment, never by a default. */
    static final List<String> REQUIRED_KEYS = List.of(
            "spring.data.redis.host",
            "spring.security.oauth2.resourceserver.jwt.jwk-set-uri",
            "eureka.client.service-url.defaultZone",
            "gateway.routing.allowlist");

    /** Switches that must stay off in production: the documentation answers 404. */
    static final List<String> FORBIDDEN_SWITCHES = List.of(
            "springdoc.api-docs.enabled",
            "springdoc.swagger-ui.enabled");

    /** Environment the keys are resolved against; set by Spring before the check runs. */
    private Environment environment;

    /**
     * Receives the environment the keys are resolved against.
     *
     * @param springEnvironment environment holding the profile's properties
     */
    @Override
    public void setEnvironment(Environment springEnvironment) {
        this.environment = springEnvironment;
    }

    /**
     * Fails the startup when a required key is blank or unresolved, or when the
     * API docs are switched on.
     *
     * @param beanFactory the bean factory being prepared; not used
     */
    @Override
    public void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory) {
        List<String> problems = new ArrayList<>();
        List<String> missing = REQUIRED_KEYS.stream().filter(key -> !isSet(key)).toList();
        if (!missing.isEmpty()) {
            problems.add("The prod profile requires a non-blank value for: " + String.join(", ", missing)
                    + ". Set the matching environment variables (see application-prod.yml);"
                    + " there are no development defaults.");
        }
        List<String> switchedOn = FORBIDDEN_SWITCHES.stream().filter(this::isOn).toList();
        if (!switchedOn.isEmpty()) {
            problems.add("The prod profile serves no API docs, but these are enabled: "
                    + String.join(", ", switchedOn) + ". Remove the override.");
        }
        if (!problems.isEmpty()) {
            throw new IllegalStateException(String.join(" ", problems));
        }
    }

    /**
     * Tells whether a key resolves to a non-blank value.
     *
     * @param key property name
     * @return {@code true} when the key has a non-blank resolved value
     */
    private boolean isSet(String key) {
        return !resolve(key).isBlank();
    }

    /**
     * Tells whether a switch resolves to {@code true}.
     *
     * @param key property name
     * @return {@code true} when the switch is on
     */
    private boolean isOn(String key) {
        return Boolean.parseBoolean(resolve(key).strip());
    }

    /**
     * Resolves a key, treating an unresolvable placeholder as absent.
     *
     * @param key property name
     * @return the resolved value, or an empty string when absent or unresolvable
     */
    private String resolve(String key) {
        try {
            return environment.getProperty(key, "");
        } catch (IllegalArgumentException unresolvedPlaceholder) {
            return "";
        }
    }
}
