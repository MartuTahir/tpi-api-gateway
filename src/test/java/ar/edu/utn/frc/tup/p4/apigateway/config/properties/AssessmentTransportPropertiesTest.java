package ar.edu.utn.frc.tup.p4.apigateway.config.properties;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AssessmentTransportPropertiesTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(TransportPropertiesConfiguration.class);

    @Test
    void enabled_sse_with_blank_path_fails_during_property_binding() {
        contextRunner.withPropertyValues(
                "gateway.assessment-transport.git-max-concurrent=50",
                "gateway.assessment-transport.git-header-timeout=300s",
                "gateway.assessment-transport.git-response-idle-timeout=300s",
                "gateway.assessment-transport.git-connect-timeout=5s",
                "gateway.assessment-transport.sse-enabled=true",
                "gateway.assessment-transport.sse-path=",
                "gateway.assessment-transport.sse-max-concurrent=50",
                "gateway.assessment-transport.sse-header-timeout=300s",
                "gateway.assessment-transport.sse-response-idle-timeout=300s",
                "gateway.assessment-transport.sse-connect-timeout=5s",
                "gateway.assessment-transport.overload-retry-after=5s",
                "gateway.assessment-transport.unavailable-retry-after=10s")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).hasRootCauseInstanceOf(IllegalArgumentException.class)
                            .hasRootCauseMessage("gateway.assessment-transport.sse-path is required when sse-enabled is true");
                });
    }

    @Test
    void connect_timeout_cannot_exceed_integer_millisecond_route_metadata() {
        assertThatThrownBy(() -> new AssessmentTransportProperties(50, java.time.Duration.ofSeconds(300),
                java.time.Duration.ofSeconds(300), java.time.Duration.ofMillis((long) Integer.MAX_VALUE + 1),
                false, "", 50, java.time.Duration.ofSeconds(300), java.time.Duration.ofSeconds(300),
                java.time.Duration.ofSeconds(5), java.time.Duration.ofSeconds(5), java.time.Duration.ofSeconds(10), java.time.Duration.ofMinutes(30), java.time.Duration.ofMinutes(60)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("git-connect-timeout must not exceed 2147483647ms");
    }

    @Test
    void sse_paths_whose_ant_pattern_overlaps_git_are_rejected() {
        for (String path : new String[] {
                "/api/practical-challenge/assessment/**",
                "/api/practical-challenge/assessment/g*/**",
                "/api/practical-challenge/assessment/git/**",
                "/api/practical-challenge/assessment/**/ai/**",
                "/api/practical-challenge/assessment/{profile}/**"
        }) {
            assertThatThrownBy(() -> properties(true, path))
                    .as("SSE path %s overlaps the Git route", path)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("disjoint from Git");
        }
    }

    @Test
    void disjoint_private_sse_patterns_remain_valid() {
        assertThat(properties(true, "/api/practical-challenge/assessment/ai/**").ssePath())
                .isEqualTo("/api/practical-challenge/assessment/ai/**");
        assertThat(properties(true, "/api/practical-challenge/assessment/ai/events/**").ssePath())
                .isEqualTo("/api/practical-challenge/assessment/ai/events/**");
    }

    @Test
    void git_header_deadline_cannot_be_configured_below_one_hundred_eighty_seconds() {
        assertThatThrownBy(() -> new AssessmentTransportProperties(50, java.time.Duration.ofSeconds(179),
                java.time.Duration.ofSeconds(300), java.time.Duration.ofSeconds(5), false, "", 50,
                java.time.Duration.ofSeconds(300), java.time.Duration.ofSeconds(300), java.time.Duration.ofSeconds(5),
                java.time.Duration.ofSeconds(5), java.time.Duration.ofSeconds(10), java.time.Duration.ofMinutes(30), java.time.Duration.ofMinutes(60)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("at least 180s");
    }

    @Test
    void disabled_sse_accepts_a_blank_path_and_default_lane_size_is_fifty() {
        AssessmentTransportProperties properties = new AssessmentTransportProperties(50,
                java.time.Duration.ofSeconds(300), java.time.Duration.ofSeconds(300), java.time.Duration.ofSeconds(5),
                false, "", 50, java.time.Duration.ofSeconds(300), java.time.Duration.ofSeconds(300),
                java.time.Duration.ofSeconds(5), java.time.Duration.ofSeconds(5), java.time.Duration.ofSeconds(10), java.time.Duration.ofMinutes(30), java.time.Duration.ofMinutes(60));

        assertThat(properties.gitMaxConcurrent()).isEqualTo(50);
        assertThat(properties.ssePath()).isEmpty();
    }

    @Test
    void total_deadlines_bind_generous_defaults_and_reject_non_positive_values() {
        var configured = contextRunner.withPropertyValues(
                "gateway.assessment-transport.git-max-concurrent=50",
                "gateway.assessment-transport.git-header-timeout=300s",
                "gateway.assessment-transport.git-response-idle-timeout=300s",
                "gateway.assessment-transport.git-connect-timeout=5s",
                "gateway.assessment-transport.sse-max-concurrent=50",
                "gateway.assessment-transport.sse-header-timeout=300s",
                "gateway.assessment-transport.sse-response-idle-timeout=300s",
                "gateway.assessment-transport.sse-connect-timeout=5s",
                "gateway.assessment-transport.overload-retry-after=5s",
                "gateway.assessment-transport.unavailable-retry-after=10s");
        configured.run(context -> {
            assertThat(context).hasNotFailed();
            var properties = context.getBean(AssessmentTransportProperties.class);
            assertThat(properties.gitMaxDuration()).isEqualTo(java.time.Duration.ofMinutes(30));
            assertThat(properties.sseMaxDuration()).isEqualTo(java.time.Duration.ofMinutes(60));
        });
        for (String profile : new String[]{"git", "sse"}) {
            for (String value : new String[]{"0s", "-1s"}) {
                configured.withPropertyValues("gateway.assessment-transport." + profile + "-max-duration=" + value)
                        .run(context -> assertThat(context).hasFailed());
            }
        }
    }

    @Test
    void total_deadlines_must_cover_each_profiles_header_and_idle_deadlines() {
        var configured = contextRunner.withPropertyValues(
                "gateway.assessment-transport.git-max-concurrent=50",
                "gateway.assessment-transport.git-header-timeout=180s",
                "gateway.assessment-transport.git-response-idle-timeout=180s",
                "gateway.assessment-transport.git-connect-timeout=5s",
                "gateway.assessment-transport.sse-max-concurrent=50",
                "gateway.assessment-transport.sse-header-timeout=180s",
                "gateway.assessment-transport.sse-response-idle-timeout=180s",
                "gateway.assessment-transport.sse-connect-timeout=5s",
                "gateway.assessment-transport.overload-retry-after=5s",
                "gateway.assessment-transport.unavailable-retry-after=10s");
        for (String profile : new String[]{"git", "sse"}) {
            configured.withPropertyValues("gateway.assessment-transport." + profile + "-max-duration=2m")
                    .run(context -> assertThat(context.getStartupFailure()).hasRootCauseMessage(
                            "gateway.assessment-transport." + profile + "-max-duration must be at least "
                                    + profile + "-header-timeout"));
            for (String phase : new String[]{"header", "response-idle"}) {
                configured.withPropertyValues(
                        "gateway.assessment-transport." + profile + "-max-duration=3m",
                        "gateway.assessment-transport." + profile + "-" + phase + "-timeout=4m")
                        .run(context -> assertThat(context.getStartupFailure()).hasRootCauseMessage(
                                "gateway.assessment-transport." + profile + "-max-duration must be at least "
                                        + profile + "-" + phase + "-timeout"));
            }
        }
        configured.withPropertyValues("gateway.assessment-transport.git-max-duration=3m",
                "gateway.assessment-transport.sse-max-duration=3m")
                .run(context -> assertThat(context).hasNotFailed());
    }

    private AssessmentTransportProperties properties(boolean sseEnabled, String ssePath) {
        return new AssessmentTransportProperties(50, java.time.Duration.ofSeconds(300),
                java.time.Duration.ofSeconds(300), java.time.Duration.ofSeconds(5), sseEnabled, ssePath, 50,
                java.time.Duration.ofSeconds(300), java.time.Duration.ofSeconds(300),
                java.time.Duration.ofSeconds(5), java.time.Duration.ofSeconds(5), java.time.Duration.ofSeconds(10), java.time.Duration.ofMinutes(30), java.time.Duration.ofMinutes(60));
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(AssessmentTransportProperties.class)
    static class TransportPropertiesConfiguration {
    }
}
