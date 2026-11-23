package ar.edu.utn.frc.tup.p4.apigateway.support;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.AgentProperties;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.io.ClassPathResource;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Properties;

/** Loads the production {@code agent-routes.yml} exactly as the application binds it. */
public final class AgentRoutesFile {

    /** @return the routes of the shipped allowlist file */
    public static List<AgentProperties.Route> routes() {
        YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("agent-routes.yml"));
        Properties flat = yaml.getObject();
        Binder binder = new Binder(ConfigurationPropertySources.from(
                new MapPropertySource("agent-routes", new HashMap<>((java.util.Map) flat))));
        return binder.bind("gateway.agent.routes", Bindable.listOf(AgentProperties.Route.class))
                .orElseThrow(() -> new IllegalStateException("agent-routes.yml has no gateway.agent.routes"));
    }

    /** @return agent properties wrapping the shipped allowlist */
    public static AgentProperties properties() {
        return new AgentProperties(Duration.ofSeconds(2), Duration.ofSeconds(5), routes());
    }

    private AgentRoutesFile() {
    }
}
