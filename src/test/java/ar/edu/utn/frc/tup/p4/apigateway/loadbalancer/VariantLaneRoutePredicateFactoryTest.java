package ar.edu.utn.frc.tup.p4.apigateway.loadbalancer;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.VariantProperties;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.client.DefaultServiceInstance;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.discovery.ReactiveDiscoveryClient;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Lane entry: one valid line with at least one usable hint, nothing else. A hint is usable when it is
 * on the allowlist or, in the any-hint mode, when an instance of the service declares it.
 */
class VariantLaneRoutePredicateFactoryTest {

    private static final String SERVICE = "course-service";

    private static ServiceInstance instance(String id, String hints) {
        Map<String, String> metadata = hints == null ? Map.of() : Map.of("hint", hints);
        return new DefaultServiceInstance(id, SERVICE, "localhost", 9000, false, metadata);
    }

    private static ReactiveDiscoveryClient discovery(ServiceInstance... instances) {
        return new ReactiveDiscoveryClient() {
            @Override
            public String description() {
                return "test";
            }

            @Override
            public Flux<ServiceInstance> getInstances(String serviceId) {
                return SERVICE.equals(serviceId) ? Flux.just(instances) : Flux.empty();
            }

            @Override
            public Flux<String> getServices() {
                return Flux.just(SERVICE);
            }
        };
    }

    private static boolean entersLane(List<String> allowed, ReactiveDiscoveryClient discovery, String... lines) {
        VariantProperties props = new VariantProperties(true, null, allowed, List.of());
        MockServerHttpRequest.BaseBuilder<?> request = MockServerHttpRequest.get("/api/course/public/ping");
        for (String line : lines) {
            request = request.header(VariantServiceInstanceListSupplier.VARIANT_HEADER, line);
        }
        VariantLaneRoutePredicateFactory.Config config = new VariantLaneRoutePredicateFactory.Config();
        config.setServiceId(SERVICE);
        return Boolean.TRUE.equals(Mono.from(new VariantLaneRoutePredicateFactory(props, discovery)
                .applyAsync(config).apply(MockServerWebExchange.from(request))).block());
    }

    private static boolean entersLane(List<String> allowed, String... lines) {
        return entersLane(allowed, discovery(), lines);
    }

    @Test
    void an_allowlisted_hint_enters_the_lane() {
        assertThat(entersLane(List.of("ramiro"), "ramiro")).isTrue();
    }

    @Test
    void any_allowlisted_hint_of_the_list_is_enough() {
        assertThat(entersLane(List.of("martina"), "ramiro,martina")).isTrue();
    }

    @Test
    void a_valid_hint_that_is_not_allowlisted_stays_stable() {
        assertThat(entersLane(List.of("ramiro"), "foo")).isFalse();
    }

    @Test
    void an_empty_allowlist_never_enters_the_lane() {
        assertThat(entersLane(List.of(), "ramiro")).isFalse();
    }

    @Test
    void repeated_lines_stay_stable_even_when_one_is_allowlisted() {
        assertThat(entersLane(List.of("ramiro", "qa"), "ramiro", "qa")).isFalse();
    }

    @Test
    void a_malformed_line_stays_stable() {
        assertThat(entersLane(List.of("ramiro", "qa"), "ramiro, qa")).isFalse();
        assertThat(entersLane(List.of("ramiro"), "RAMIRO")).isFalse();
    }

    @Test
    void no_header_stays_stable() {
        assertThat(entersLane(List.of("ramiro"))).isFalse();
    }

    @Test
    void any_hint_mode_enters_the_lane_when_an_instance_of_the_service_declares_the_hint() {
        ReactiveDiscoveryClient discovery = discovery(instance("stable", null), instance("ramiro", "ramiro"));

        assertThat(entersLane(List.of("*"), discovery, "ramiro")).isTrue();
        assertThat(entersLane(List.of("*"), discovery, "ghost,ramiro")).isTrue();
    }

    @Test
    void any_hint_mode_stays_stable_when_nobody_declares_the_hint() {
        ReactiveDiscoveryClient discovery = discovery(instance("stable", null), instance("ramiro", "ramiro"));

        assertThat(entersLane(List.of("*"), discovery, "ghost")).isFalse();
    }

    @Test
    void any_hint_mode_stays_stable_without_variant_instances_and_for_bad_selectors() {
        ReactiveDiscoveryClient onlyStable = discovery(instance("stable", null));
        ReactiveDiscoveryClient discovery = discovery(instance("stable", null), instance("ramiro", "ramiro"));

        assertThat(entersLane(List.of("*"), onlyStable, "ramiro")).isFalse();
        assertThat(entersLane(List.of("*"), discovery, "ramiro", "ramiro")).isFalse();
        assertThat(entersLane(List.of("*"), discovery, "RAMIRO")).isFalse();
        assertThat(entersLane(List.of("*"), discovery)).isFalse();
    }

    @Test
    void any_hint_mode_ignores_an_instance_with_a_malformed_hint() {
        ReactiveDiscoveryClient discovery = discovery(instance("stable", null), instance("typo", "Ramiro"));

        assertThat(entersLane(List.of("*"), discovery, "ramiro")).isFalse();
    }
}
