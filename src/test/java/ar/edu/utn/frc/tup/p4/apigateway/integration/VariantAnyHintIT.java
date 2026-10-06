package ar.edu.utn.frc.tup.p4.apigateway.integration;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.VariantProperties;
import ar.edu.utn.frc.tup.p4.apigateway.loadbalancer.ServedByHeaderFilter;
import ar.edu.utn.frc.tup.p4.apigateway.security.CookieOrHeaderBearerConverter;
import ar.edu.utn.frc.tup.p4.apigateway.support.TokenFactory;
import ar.edu.utn.frc.tup.p4.apigateway.support.VariantInstancesTest;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.util.UUID;

import static ar.edu.utn.frc.tup.p4.apigateway.loadbalancer.VariantServiceInstanceListSupplier.VARIANT_HEADER;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * With {@code gateway.variants.hints=*} no list is needed: a hint selects the instances that declare it,
 * and a hint nobody declares is plain stable traffic.
 */
class VariantAnyHintIT extends VariantInstancesTest {

    @Autowired
    ReactiveStringRedisTemplate redis;

    @Autowired
    VariantProperties props;

    @Test
    void the_context_runs_in_the_any_hint_mode() {
        assertThat(props.anyHint()).as("hints=%s", props.hints()).isTrue();
    }

    @DynamicPropertySource
    static void anyHint(DynamicPropertyRegistry r) {
        r.add("gateway.variants.enabled", () -> "true");
        r.add("gateway.variants.hints", () -> "*");
        r.add("gateway.variants.excluded-services", () -> "");
        r.add("gateway.bulkhead.max-concurrent-calls", () -> "1");
    }

    @Test
    void a_hint_declared_by_an_instance_reaches_it_with_no_allowlist() {
        client.get().uri("/api/users/public/ping").header(VARIANT_HEADER, "ramiro")
                .exchange().expectStatus().isOk()
                .expectHeader().valueMatches(ServedByHeaderFilter.SERVED_BY_HEADER, "users-ramiro-[ab]");
    }

    @Test
    void a_hint_nobody_declares_is_plain_stable_traffic_that_keeps_the_session_cookie() throws Exception {
        UUID user = UUID.randomUUID();
        seedSession(redis, user, "sid-any-ghost");
        String jwt = TokenFactory.person(user, "sid-any-ghost");

        client.get().uri("/api/users/me")
                .cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, jwt)
                .header(VARIANT_HEADER, "ghost")
                .exchange().expectStatus().isOk()
                .expectHeader().doesNotExist(ServedByHeaderFilter.SERVED_BY_HEADER);

        RecordedRequest received = lastRequestToDestination();
        assertThat(received.getHeader("Cookie")).contains(CookieOrHeaderBearerConverter.ACCESS_COOKIE + "=");
        assertThat(received.getHeader(VARIANT_HEADER)).isNull();
    }

    @Test
    void a_hint_declared_by_an_instance_of_another_service_does_not_enter_this_services_lane() {
        client.get().uri("/api/users/public/ping").header(VARIANT_HEADER, "solo")
                .exchange().expectStatus().isOk()
                .expectHeader().doesNotExist(ServedByHeaderFilter.SERVED_BY_HEADER);
    }
}
