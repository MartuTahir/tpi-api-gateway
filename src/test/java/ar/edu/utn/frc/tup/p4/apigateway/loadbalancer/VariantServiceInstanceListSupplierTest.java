package ar.edu.utn.frc.tup.p4.apigateway.loadbalancer;

import org.junit.jupiter.api.Test;
import org.springframework.cloud.client.DefaultServiceInstance;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.loadbalancer.DefaultRequest;
import org.springframework.cloud.client.loadbalancer.Request;
import org.springframework.cloud.client.loadbalancer.RequestData;
import org.springframework.cloud.client.loadbalancer.RequestDataContext;
import org.springframework.cloud.loadbalancer.core.ServiceInstanceListSupplier;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;

import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static ar.edu.utn.frc.tup.p4.apigateway.loadbalancer.VariantServiceInstanceListSupplier.VARIANT_HEADER;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Unit tests for the six candidate-selection rules, without a Spring context.
 */
class VariantServiceInstanceListSupplierTest {

    private static final ServiceInstance STABLE = instance("users-stable", null);
    private static final ServiceInstance RAMIRO = instance("users-ramiro", "ramiro");
    private static final ServiceInstance QA = instance("users-qa", "qa,martina");

    private final VariantServiceInstanceListSupplier supplier =
            new VariantServiceInstanceListSupplier(delegate(List.of(STABLE, RAMIRO, QA)),
                    Set.of("ramiro", "qa", "martina"));

    private static ServiceInstance instance(String instanceId, String hints) {
        Map<String, String> metadata = hints == null ? Map.of() : Map.of("hint", hints);
        return new DefaultServiceInstance(instanceId, "users-service", "localhost", 9000, false, metadata);
    }

    @SuppressWarnings("rawtypes")
    private static ServiceInstanceListSupplier delegate(List<ServiceInstance> instances) {
        return new ServiceInstanceListSupplier() {
            @Override
            public String getServiceId() {
                return "users-service";
            }

            @Override
            public Flux<List<ServiceInstance>> get() {
                return Flux.just(instances);
            }

            @Override
            public Flux<List<ServiceInstance>> get(Request request) {
                return Flux.just(instances);
            }
        };
    }

    private List<ServiceInstance> select(String... headerValues) {
        MockServerHttpRequest.BaseBuilder<?> builder =
                MockServerHttpRequest.get("http://localhost/api/users/public/ping");
        for (String value : headerValues) {
            builder.header(VARIANT_HEADER, value);
        }
        RequestData data = new RequestData(builder.build());
        Request<RequestDataContext> request = new DefaultRequest<>(new RequestDataContext(data));
        return supplier.get(request).blockFirst();
    }

    private List<ServiceInstance> selectWith(VariantServiceInstanceListSupplier custom, String... headerValues) {
        MockServerHttpRequest.BaseBuilder<?> builder =
                MockServerHttpRequest.get("http://localhost/api/users/public/ping");
        for (String value : headerValues) {
            builder.header(VARIANT_HEADER, value);
        }
        RequestData data = new RequestData(builder.build());
        Request<RequestDataContext> request = new DefaultRequest<>(new RequestDataContext(data));
        return custom.get(request).blockFirst();
    }

    private static List<String> ids(List<ServiceInstance> instances) {
        return instances.stream().map(ServiceInstance::getInstanceId).toList();
    }

    @Test
    void rule3_without_the_header_only_stable_instances_are_returned() {
        assertThat(ids(select())).containsExactly("users-stable");
    }

    @Test
    void rule2_an_unmatched_hint_falls_back_to_stable_instances() {
        assertThat(ids(select("ghost"))).containsExactly("users-stable");
    }

    @Test
    void rule1_the_first_matching_hint_wins() {
        assertThat(ids(select("qa,ramiro"))).containsExactly("users-qa");
        assertThat(ids(select("ramiro,qa"))).containsExactly("users-ramiro");
    }

    @Test
    void rule4_an_instance_with_several_hints_matches_any_of_them() {
        assertThat(ids(select("martina"))).containsExactly("users-qa");
        assertThat(ids(select("qa"))).containsExactly("users-qa");
    }

    @Test
    void rule5_a_service_with_only_variants_and_no_match_returns_an_empty_list() {
        VariantServiceInstanceListSupplier variantsOnly =
                new VariantServiceInstanceListSupplier(delegate(List.of(RAMIRO, QA)),
                        Set.of("ramiro", "qa", "martina"));

        MockServerHttpRequest.BaseBuilder<?> builder =
                MockServerHttpRequest.get("http://localhost/api/users/public/ping");
        builder.header(VARIANT_HEADER, "ghost");
        RequestData data = new RequestData(builder.build());
        Request<RequestDataContext> request = new DefaultRequest<>(new RequestDataContext(data));

        assertThat(variantsOnly.get(request).blockFirst()).isEmpty();
    }

    @Test
    void a_malformed_header_selects_only_stable_instances() {
        assertThat(ids(select("ramiro, qa"))).containsExactly("users-stable");
        assertThat(ids(select("Ramiro"))).containsExactly("users-stable");
        assertThat(ids(select("ramiro", "qa"))).containsExactly("users-stable");
        assertThat(ids(select(","))).containsExactly("users-stable");
        assertThat(ids(select("a,b,c,d,e,ramiro"))).containsExactly("users-stable");
    }

    @Test
    void a_hint_that_is_not_on_the_allowlist_never_selects_an_instance() {
        VariantServiceInstanceListSupplier onlyQa = new VariantServiceInstanceListSupplier(
                delegate(List.of(STABLE, RAMIRO, QA)), Set.of("qa"));

        assertThat(ids(selectWith(onlyQa, "ramiro"))).containsExactly("users-stable");
        assertThat(ids(selectWith(onlyQa, "qa"))).containsExactly("users-qa");
    }

    @Test
    void with_an_empty_allowlist_no_variant_is_ever_returned_and_hinted_instances_are_not_stable() {
        VariantServiceInstanceListSupplier none = new VariantServiceInstanceListSupplier(
                delegate(List.of(STABLE, RAMIRO, QA)), Set.of());

        assertThat(ids(selectWith(none))).containsExactly("users-stable");
        assertThat(ids(selectWith(none, "ramiro"))).containsExactly("users-stable");
    }

    @Test
    void an_instance_with_a_malformed_hint_is_never_served_to_hint_free_requests() {
        ServiceInstance typo = instance("users-typo", "Ramiro");
        VariantServiceInstanceListSupplier custom = new VariantServiceInstanceListSupplier(
                delegate(List.of(STABLE, typo)), Set.of("ramiro"));

        assertThat(ids(selectWith(custom))).containsExactly("users-stable");
        assertThat(ids(selectWith(custom, "ramiro"))).containsExactly("users-stable");
    }

    @Test
    void an_instance_whose_hint_is_only_a_comma_is_not_stable() {
        ServiceInstance comma = instance("users-comma", ",");
        VariantServiceInstanceListSupplier custom = new VariantServiceInstanceListSupplier(
                delegate(List.of(STABLE, comma)), Set.of("ramiro"));

        assertThat(ids(selectWith(custom))).containsExactly("users-stable");
    }

    @Test
    void hint_matching_is_case_sensitive() {
        assertThat(ids(select("RAMIRO"))).containsExactly("users-stable");
    }

    @Test
    void blank_values_carry_no_hint() {
        assertThat(ids(select(""))).containsExactly("users-stable");
        assertThat(ids(select(",,"))).containsExactly("users-stable");
        assertThat(ids(select(" , "))).containsExactly("users-stable");
    }

    @Test
    void get_without_a_request_returns_only_stable_instances() {
        assertThat(ids(supplier.get().blockFirst())).containsExactly("users-stable");
    }

    private VariantServiceInstanceListSupplier anyHint(ServiceInstance... instances) {
        return new VariantServiceInstanceListSupplier(delegate(List.of(instances)), Set.of("*"));
    }

    @Test
    void any_hint_mode_selects_the_instance_that_declares_the_requested_hint_without_a_list() {
        VariantServiceInstanceListSupplier custom = anyHint(STABLE, RAMIRO, QA);

        assertThat(ids(selectWith(custom, "ramiro"))).containsExactly("users-ramiro");
        assertThat(ids(selectWith(custom, "martina"))).containsExactly("users-qa");
        assertThat(ids(selectWith(custom, "ghost"))).containsExactly("users-stable");
        assertThat(ids(selectWith(custom))).containsExactly("users-stable");
    }

    @Test
    void any_hint_mode_keeps_the_first_match_order() {
        VariantServiceInstanceListSupplier custom = anyHint(STABLE, RAMIRO, QA);

        assertThat(ids(selectWith(custom, "martina,ramiro"))).containsExactly("users-qa");
        assertThat(ids(selectWith(custom, "ghost,ramiro"))).containsExactly("users-ramiro");
    }

    @Test
    void any_hint_mode_still_never_serves_an_instance_with_a_malformed_hint() {
        ServiceInstance typo = instance("users-typo", "Ramiro");
        VariantServiceInstanceListSupplier custom = anyHint(STABLE, typo);

        assertThat(ids(selectWith(custom))).containsExactly("users-stable");
        assertThat(ids(selectWith(custom, "ramiro"))).containsExactly("users-stable");
        assertThat(ids(selectWith(custom, "Ramiro"))).containsExactly("users-stable");
    }

    @Test
    void any_hint_mode_on_a_hinted_only_service_without_a_match_answers_nothing() {
        VariantServiceInstanceListSupplier custom = anyHint(RAMIRO);

        assertThat(ids(selectWith(custom, "qa"))).isEmpty();
    }
}
