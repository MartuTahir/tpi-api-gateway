package ar.edu.utn.frc.tup.p4.apigateway.loadbalancer;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.VariantProperties;
import org.junit.jupiter.api.Test;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Lane entry: one valid line with at least one allowlisted hint, nothing else.
 */
class VariantLaneRoutePredicateFactoryTest {

    private static boolean entersLane(List<String> allowed, String... lines) {
        VariantProperties props = new VariantProperties(true, null, allowed, List.of());
        MockServerHttpRequest.BaseBuilder<?> request = MockServerHttpRequest.get("/api/course/public/ping");
        for (String line : lines) {
            request = request.header(VariantServiceInstanceListSupplier.VARIANT_HEADER, line);
        }
        return new VariantLaneRoutePredicateFactory(props)
                .apply(new VariantLaneRoutePredicateFactory.Config())
                .test(MockServerWebExchange.from(request));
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
}
