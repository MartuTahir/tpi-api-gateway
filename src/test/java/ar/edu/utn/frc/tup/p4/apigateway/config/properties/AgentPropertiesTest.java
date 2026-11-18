package ar.edu.utn.frc.tup.p4.apigateway.config.properties;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AgentPropertiesTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(2);
    private static final Duration RETRY = Duration.ofSeconds(5);

    private static AgentProperties with(AgentProperties.Route route) {
        return new AgentProperties(TIMEOUT, RETRY, List.of(route));
    }

    @Test
    void durations_must_be_sane() {
        assertThatThrownBy(() -> new AgentProperties(Duration.ZERO, RETRY, List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AgentProperties(null, RETRY, List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AgentProperties(TIMEOUT, Duration.ofMillis(500), List.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void a_missing_route_list_means_deny_everything_not_an_error() {
        assertThat(new AgentProperties(TIMEOUT, RETRY, null).routes()).isEmpty();
    }

    @Test
    void malformed_entries_stop_the_startup() {
        assertThatThrownBy(() -> with(new AgentProperties.Route("FETCH", "/api/x/y", "agent.read", null)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> with(new AgentProperties.Route("GET", "/users/me", "agent.read", null)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> with(new AgentProperties.Route("GET", "/api/course/**", "agent.read", null)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> with(new AgentProperties.Route("GET", "/api/course/", "agent.read", null)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> with(new AgentProperties.Route("GET", "/api/course/x", "agent.admin", null)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> with(new AgentProperties.Route("GET", "/api/course/x", null, null)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> with(new AgentProperties.Route("GET", "/api/course/x", "agent.read", 0L)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void a_duplicated_method_and_path_stops_the_startup() {
        AgentProperties.Route route = new AgentProperties.Route("GET", "/api/course/x", "agent.read", null);
        assertThatThrownBy(() -> new AgentProperties(TIMEOUT, RETRY, List.of(route, route)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("twice");
    }
}
