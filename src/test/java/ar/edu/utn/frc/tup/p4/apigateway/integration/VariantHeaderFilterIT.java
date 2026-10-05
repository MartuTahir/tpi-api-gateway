package ar.edu.utn.frc.tup.p4.apigateway.integration;

import ar.edu.utn.frc.tup.p4.apigateway.security.CookieOrHeaderBearerConverter;
import ar.edu.utn.frc.tup.p4.apigateway.support.TokenFactory;
import ar.edu.utn.frc.tup.p4.apigateway.support.VariantGatewayTest;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.util.UUID;

import static ar.edu.utn.frc.tup.p4.apigateway.loadbalancer.VariantServiceInstanceListSupplier.VARIANT_HEADER;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * The variant lane only carries a clean header and never carries the caller's access cookie.
 */
class VariantHeaderFilterIT extends VariantGatewayTest {

    @Autowired
    ReactiveStringRedisTemplate redis;

    @DynamicPropertySource
    static void variantsEnabled(DynamicPropertyRegistry r) {
        r.add("gateway.variants.enabled", () -> "true");
    }

    private WebTestClient.ResponseSpec ping(String... hintValues) {
        WebTestClient.RequestHeadersSpec<?> spec = client.get().uri("/api/users/public/ping");
        for (String hint : hintValues) {
            spec = spec.header(VARIANT_HEADER, hint);
        }
        return spec.exchange();
    }

    @Test
    void a_header_with_a_space_reaches_no_variant_instance() throws Exception {
        int ramiro = RAMIRO_A.getRequestCount() + RAMIRO_B.getRequestCount() + QA.getRequestCount();

        ping("ramiro, qa").expectStatus().isOk();

        assertThat(RAMIRO_A.getRequestCount() + RAMIRO_B.getRequestCount() + QA.getRequestCount())
                .as("no variant instance saw the request").isEqualTo(ramiro);
        assertThat(lastRequestToDestination().getHeader(VARIANT_HEADER)).isNull();
    }

    @Test
    void two_header_lines_are_dropped_and_the_request_goes_to_a_stable_instance() throws Exception {
        int variants = RAMIRO_A.getRequestCount() + RAMIRO_B.getRequestCount() + QA.getRequestCount();

        ping("ramiro", "qa").expectStatus().isOk();

        assertThat(RAMIRO_A.getRequestCount() + RAMIRO_B.getRequestCount() + QA.getRequestCount())
                .isEqualTo(variants);
        assertThat(lastRequestToDestination().getHeader(VARIANT_HEADER)).isNull();
    }

    @Test
    void upper_case_and_a_lone_comma_never_select_a_variant() throws Exception {
        int variants = RAMIRO_A.getRequestCount() + RAMIRO_B.getRequestCount() + QA.getRequestCount();

        ping("Ramiro").expectStatus().isOk();
        ping(",").expectStatus().isOk();
        ping("Ramiro,ramiro").expectStatus().isOk();
        ping("-").expectStatus().isOk();
        ping("a,b,c,d,e,ramiro").expectStatus().isOk();

        assertThat(RAMIRO_A.getRequestCount() + RAMIRO_B.getRequestCount() + QA.getRequestCount())
                .isEqualTo(variants);
    }

    @Test
    void the_variant_lane_strips_the_access_cookie_and_keeps_the_other_cookies() throws Exception {
        UUID user = UUID.randomUUID();
        seedSession(redis, user, "sid-variant");
        String jwt = TokenFactory.person(user, "sid-variant");

        client.get().uri("/api/users/me")
                .cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, jwt)
                .cookie("theme", "dark")
                .header(VARIANT_HEADER, "ramiro")
                .exchange().expectStatus().isOk();

        RecordedRequest received = requestToAnyRamiro();
        assertThat(received.getHeader("Cookie")).isEqualTo("theme=dark");
        assertThat(received.getHeader(VARIANT_HEADER)).isEqualTo("ramiro");
    }

    @Test
    void a_valid_hint_that_is_not_allowlisted_stays_on_the_stable_lane() throws Exception {
        UUID user = UUID.randomUUID();
        seedSession(redis, user, "sid-foo");
        String jwt = TokenFactory.person(user, "sid-foo");

        client.get().uri("/api/users/me")
                .cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, jwt)
                .header(VARIANT_HEADER, "foo")
                .exchange().expectStatus().isOk();

        RecordedRequest received = lastRequestToDestination();
        assertThat(received.getHeader("Cookie"))
                .as("not allowlisted: the request runs on the stable lane and keeps its session cookie")
                .contains(CookieOrHeaderBearerConverter.ACCESS_COOKIE + "=");
        assertThat(received.getHeader(VARIANT_HEADER)).isNull();
    }

    @Test
    void repeated_header_lines_stay_on_the_stable_lane_even_when_one_line_is_allowlisted() throws Exception {
        UUID user = UUID.randomUUID();
        seedSession(redis, user, "sid-two-lines");
        String jwt = TokenFactory.person(user, "sid-two-lines");

        client.get().uri("/api/users/me")
                .cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, jwt)
                .header(VARIANT_HEADER, "ramiro")
                .header(VARIANT_HEADER, "qa")
                .exchange().expectStatus().isOk();

        RecordedRequest received = lastRequestToDestination();
        assertThat(received.getHeader("Cookie"))
                .as("two lines are not a valid selector: stable lane, session cookie untouched")
                .contains(CookieOrHeaderBearerConverter.ACCESS_COOKIE + "=");
        assertThat(received.getHeader(VARIANT_HEADER)).isNull();
    }

    @Test
    void the_stable_lane_keeps_the_access_cookie_exactly_as_today() throws Exception {
        UUID user = UUID.randomUUID();
        seedSession(redis, user, "sid-stable");
        String jwt = TokenFactory.person(user, "sid-stable");

        client.get().uri("/api/users/me")
                .cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, jwt)
                .exchange().expectStatus().isOk();

        assertThat(lastRequestToDestination().getHeader("Cookie"))
                .contains(CookieOrHeaderBearerConverter.ACCESS_COOKIE + "=");
    }
}
