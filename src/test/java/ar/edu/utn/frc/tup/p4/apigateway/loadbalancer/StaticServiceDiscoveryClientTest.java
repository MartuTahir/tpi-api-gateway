package ar.edu.utn.frc.tup.p4.apigateway.loadbalancer;

import ar.edu.utn.frc.tup.p4.apigateway.config.StaticServiceDiscoveryConfig;
import ar.edu.utn.frc.tup.p4.apigateway.config.properties.StaticServiceProperties;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.client.DefaultServiceInstance;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.discovery.ReactiveDiscoveryClient;
import org.springframework.cloud.client.discovery.composite.reactive.ReactiveCompositeDiscoveryClient;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class StaticServiceDiscoveryClientTest {

    private final ReactiveDiscoveryClient registry = mock(ReactiveDiscoveryClient.class);
    private final StaticServiceProperties properties =
            new StaticServiceProperties(Map.of("mcp-service", "http://mcp.tailnet.example:8104"));

    @Test
    void a_static_service_is_answered_with_the_fixed_instance_and_never_asks_the_registry() {
        List<ServiceInstance> found = new StaticServiceDiscoveryClient(registry, properties)
                .getInstances("mcp-service").collectList().block();

        assertThat(found).hasSize(1);
        assertThat(found.get(0).getHost()).isEqualTo("mcp.tailnet.example");
        assertThat(found.get(0).getPort()).isEqualTo(8104);
        assertThat(found.get(0).isSecure()).isFalse();
        assertThat(found.get(0).getServiceId()).isEqualTo("mcp-service");
        verifyNoInteractions(registry);
    }

    @Test
    void the_lookup_ignores_case_and_defaults_the_port_from_the_scheme() {
        var client = new StaticServiceDiscoveryClient(registry,
                new StaticServiceProperties(Map.of("MCP-Service", "https://mcp.example")));

        ServiceInstance instance = client.getInstances("MCP-SERVICE").blockFirst();

        assertThat(instance.getPort()).isEqualTo(443);
        assertThat(instance.isSecure()).isTrue();
    }

    @Test
    void every_other_service_goes_to_the_registry() {
        ServiceInstance real = new DefaultServiceInstance("c-1", "course-service", "10.0.0.5", 8086, false);
        when(registry.getInstances("course-service")).thenReturn(Flux.just(real));

        var found = new StaticServiceDiscoveryClient(registry, properties).getInstances("course-service")
                .collectList().block();

        assertThat(found).containsExactly(real);
        verify(registry).getInstances("course-service");
    }

    @Test
    void the_service_list_includes_the_static_services() {
        when(registry.getServices()).thenReturn(Flux.just("course-service"));

        assertThat(new StaticServiceDiscoveryClient(registry, properties).getServices().collectList().block())
                .containsExactlyInAnyOrder("course-service", "mcp-service");
    }

    @Test
    void blank_urls_are_ignored_and_invalid_ones_stop_the_startup() {
        assertThat(new StaticServiceProperties(Map.of("mcp-service", " ")).any()).isFalse();
        assertThat(new StaticServiceProperties(null).any()).isFalse();
        assertThatThrownBy(() -> new StaticServiceProperties(Map.of("mcp-service", "mcp:8104")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new StaticServiceProperties(Map.of("mcp-service", "ftp://x:1")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void the_post_processor_wraps_only_the_composite_client_and_only_with_static_urls() {
        var composite = mock(ReactiveCompositeDiscoveryClient.class);
        var withUrls = StaticServiceDiscoveryConfig.staticServiceDiscoveryPostProcessor(properties);
        var withoutUrls = StaticServiceDiscoveryConfig.staticServiceDiscoveryPostProcessor(
                new StaticServiceProperties(Map.of()));

        assertThat(withUrls.postProcessAfterInitialization(composite, "c")).isInstanceOf(StaticServiceDiscoveryClient.class);
        assertThat(withUrls.postProcessAfterInitialization("other", "o")).isEqualTo("other");
        assertThat(withoutUrls.postProcessAfterInitialization(composite, "c")).isSameAs(composite);
    }
}
