package ar.edu.utn.frc.tup.p4.apigateway.config;

import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.EnvironmentAware;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.util.PlaceholderResolutionException;

import java.util.ArrayList;
import java.util.List;

/**
 * Refuses to start the {@code prod} profile with a missing or empty
 * deployment setting, or with a development switch turned back on.
 *
 * <p>{@code application-prod.yml} declares the deployment-owned keys as
 * {@code ${VAR}} with no default, but that alone does not stop the gateway: a
 * variable set to an empty string resolves to {@code ""}. A placeholder that
 * cannot be resolved, nested ones included, is reported by the name of the
 * missing variable only, since Spring's own message quotes the whole value
 * and a URL may carry credentials. The check also refuses an override that
 * switches the API docs or the static webjar mappings back on, since
 * production must answer 404 there. The two springdoc switches are gated by
 * {@code @ConditionalOnProperty} without a {@code havingValue}, which treats
 * every value except a literal {@code false} (any case) as on, so {@code off},
 * {@code 0}, {@code no} and an empty value count as on there. The static
 * mappings switch is bound as a boolean, so {@code TRUE}, {@code 1},
 * {@code yes} and {@code on} count as on.
 * It fails during context refresh, before the application beans are created,
 * reports every problem at once and never prints a resolved value.
 *
 * <p>Loopback values such as {@code localhost} are not rejected: a single-host
 * deployment can legitimately use them. Variant routing is deliberately left
 * alone: the deployed environment enables it with the {@code *} hint on purpose.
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

    /**
     * Switches that must stay off in production: the documentation answers 404,
     * and without the last one Spring Boot still serves the Swagger UI webjar
     * under {@code /webjars/**}.
     */
    static final List<String> FORBIDDEN_SWITCHES = List.of(
            "springdoc.api-docs.enabled",
            "springdoc.swagger-ui.enabled",
            "spring.web.resources.add-mappings");

    /** Prefix of the switches whose condition accepts any value but a literal {@code false}. */
    private static final String SPRINGDOC_PREFIX = "springdoc.";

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
     * Fails the startup when a required key is blank or cannot be resolved, or when a
     * forbidden switch is on.
     *
     * @param beanFactory the bean factory being prepared; not used
     */
    @Override
    public void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory) {
        List<String> problems = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        for (String key : REQUIRED_KEYS) {
            try {
                if (environment.getProperty(key, "").isBlank()) {
                    missing.add(key);
                }
            } catch (IllegalArgumentException unresolved) {
                // Its own problem, named by the placeholder that is missing, which may be nested,
                // e.g. EUREKA_URL=http://${DISCOVERY_HOST}:8761/eureka/. Spring's message is not
                // reused: it quotes the whole value, credentials in a URL included.
                problems.add("Could not resolve " + key + ": " + describe(unresolved) + ".");
            }
        }
        if (!missing.isEmpty()) {
            problems.add("The prod profile requires a non-blank value for: " + String.join(", ", missing)
                    + ". Set the matching environment variables (see application-prod.yml);"
                    + " there are no development defaults.");
        }
        List<String> switchedOn = new ArrayList<>();
        for (String key : FORBIDDEN_SWITCHES) {
            try {
                if (isOn(key)) {
                    switchedOn.add(key);
                }
            } catch (BindException | IllegalArgumentException unreadable) {
                // Neither exception's message is reused: both quote the value that failed.
                problems.add("Could not read " + key + ": it is not a boolean or has an unresolved placeholder.");
            }
        }
        if (!switchedOn.isEmpty()) {
            problems.add("The prod profile must keep these switched off: "
                    + String.join(", ", switchedOn) + ". Remove the override.");
        }
        if (!problems.isEmpty()) {
            throw new IllegalStateException(String.join(" ", problems));
        }
    }

    /**
     * Reads a switch the way the component it controls does. springdoc's two
     * switches are gated by {@code @ConditionalOnProperty} without a
     * {@code havingValue}, so only a literal {@code false} (any case) turns
     * them off and a present value of {@code off}, {@code 0}, {@code no} or an
     * empty string leaves them on. Any other switch is bound as a boolean with
     * Spring's own conversion. An absent switch is off.
     *
     * @param key property name
     * @return {@code true} when the switch is on
     */
    private boolean isOn(String key) {
        if (key.startsWith(SPRINGDOC_PREFIX)) {
            String raw = environment.getProperty(key);
            return raw != null && !"false".equalsIgnoreCase(raw);
        }
        return Binder.get(environment).bind(key, Boolean.class).orElse(false);
    }

    /**
     * Names what could not be resolved without repeating the value around it.
     *
     * @param failure the exception thrown while resolving a key
     * @return the placeholder name when Spring reports one, else a fixed text
     */
    private static String describe(IllegalArgumentException failure) {
        if (failure instanceof PlaceholderResolutionException placeholder) {
            return "placeholder '" + placeholder.getPlaceholder() + "' has no value";
        }
        return "a placeholder has no value";
    }
}
