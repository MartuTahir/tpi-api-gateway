package ar.edu.utn.frc.tup.p4.apigateway.loadbalancer;

import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.filter.ReactiveLoadBalancerClientFilter;
import org.springframework.http.HttpHeaders;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Unit tests for the cookie stripping done on the variant lane.
 */
class VariantHeaderFilterTest {

    @Test
    void removes_only_the_access_cookie_and_keeps_the_others_in_order() {
        assertThat(VariantHeaderFilter.withoutAccessCookie("fu_at=abc; theme=dark")).isEqualTo("theme=dark");
        assertThat(VariantHeaderFilter.withoutAccessCookie("theme=dark; fu_at=abc; lang=es"))
                .isEqualTo("theme=dark; lang=es");
        assertThat(VariantHeaderFilter.withoutAccessCookie("fu_at=abc")).isEmpty();
        assertThat(VariantHeaderFilter.withoutAccessCookie("fu_at_other=1; x=2")).isEqualTo("fu_at_other=1; x=2");
    }

    @Test
    void removes_the_platform_access_cookie_too() {
        assertThat(VariantHeaderFilter.withoutAccessCookie("fu_pat=abc; fu_at=def; theme=dark"))
                .isEqualTo("theme=dark");
        assertThat(VariantHeaderFilter.withoutAccessCookie("fu_prt=r; fu_pat=abc")).isEqualTo("fu_prt=r");
    }

    @Test
    void drops_the_cookie_header_when_nothing_is_left() {
        HttpHeaders headers = new HttpHeaders();
        headers.add(HttpHeaders.COOKIE, "fu_at=abc");

        VariantHeaderFilter.removeAccessCookie(headers);

        assertThat(headers.containsHeader(HttpHeaders.COOKIE)).isFalse();
    }

    @Test
    void handles_several_cookie_lines() {
        HttpHeaders headers = new HttpHeaders();
        headers.add(HttpHeaders.COOKIE, "fu_at=abc; a=1");
        headers.add(HttpHeaders.COOKIE, "b=2");

        VariantHeaderFilter.removeAccessCookie(headers);

        assertThat(headers.get(HttpHeaders.COOKIE)).containsExactly("a=1", "b=2");
    }

    @Test
    void runs_after_the_bulkhead_and_before_the_load_balancer_filter() {
        int bulkheadOrder = 90;
        assertThat(new VariantHeaderFilter().getOrder())
                .isGreaterThan(bulkheadOrder)
                .isLessThan(ReactiveLoadBalancerClientFilter.LOAD_BALANCER_CLIENT_FILTER_ORDER);
    }
}
