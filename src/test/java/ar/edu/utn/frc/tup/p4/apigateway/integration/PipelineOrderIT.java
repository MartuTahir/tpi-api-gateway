package ar.edu.utn.frc.tup.p4.apigateway.integration;

import ar.edu.utn.frc.tup.p4.apigateway.filters.PrivateRouteGuard;
import ar.edu.utn.frc.tup.p4.apigateway.filters.AssessmentTransportAdmissionFilter;
import ar.edu.utn.frc.tup.p4.apigateway.filters.CallerAddressFilter;
import ar.edu.utn.frc.tup.p4.apigateway.routing.AssessmentTransportRoutes;
import ar.edu.utn.frc.tup.p4.apigateway.security.CookieOrHeaderBearerConverter;
import ar.edu.utn.frc.tup.p4.apigateway.support.*;
import org.reactivestreams.Publisher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.server.reactive.ServerHttpResponseDecorator;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.core.annotation.Order;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

@Import(PipelineOrderIT.FilterSpies.class)
@org.springframework.test.context.TestPropertySource(properties = {
        "gateway.assessment-transport.git-max-concurrent=1",
        "gateway.organizations.enabled-services.33333333-3333-4333-8333-333333333333[0]="
})
class PipelineOrderIT extends AbstractGatewayTest {

    @Autowired ReactiveStringRedisTemplate redis;

    @DynamicPropertySource
    public static void properties(DynamicPropertyRegistry registry) {
        AbstractGatewayTest.properties(registry);
        registry.add("spring.cloud.discovery.client.simple.instances.practical-challenge-service[0].uri",
                () -> "http://localhost:" + DESTINATION.getPort());
    }

    @BeforeEach
    void clear() {
        FilterSequence.clear();
        FilterSpies.OBSERVED_PERMIT.set(null);
        FilterSpies.chainComplete = new CountDownLatch(1);
    }

    private void anAuthenticatedRequest() {
        UUID u = UUID.randomUUID();
        seedSession(redis, u, "sid-1");
        client.get().uri("/api/users/me")
                .cookie(CookieOrHeaderBearerConverter.ACCESS_COOKIE, TokenFactory.person(u, "sid-1"))
                .exchange().expectStatus().isOk();
    }

    private void anAuthenticatedAssessmentRequest(boolean seedKey) {
        UUID attemptId = UUID.randomUUID();
        if (seedKey) {
            redis.opsForValue().set("assessment:" + attemptId, "1791547200").block();
        }
        client.get().uri("/api/practical-challenge/assessment/ingest")
                .header("Authorization", "Bearer " + TokenFactory.assessment(
                        UUID.randomUUID(), attemptId, "practical-challenge-service", "assessment.ingest"))
                .exchange().expectStatus().isEqualTo(seedKey ? 200 : 401);
    }

    @Test
    void Spring_Security_runs_BEFORE_ALL_GlobalFilters() {
        // The premise of the whole design: if Security ran later, the guards
        // would have no validated Jwt to hang off.
        anAuthenticatedRequest();

        List<String> steps = FilterSequence.steps();
        assertThat(steps.indexOf("security")).isLessThan(steps.indexOf("order-1"));
    }

    @Test
    void the_eight_GlobalFilters_run_in_declared_order() {
        anAuthenticatedRequest();

        assertThat(FilterSequence.steps())
                .filteredOn(p -> p.startsWith("order-"))
                .containsExactly("order-1", "order-2", "order-3", "order-4",
                                 "order-5", "order-6", "order-7", "order-8");
    }

    @Test
    void the_GATEWAY_ROUTE_ATTR_is_already_populated_at_order_6() {
        // THE check the spec asks for. ServiceAudienceFilter (@Order 6) cannot
        // compare aud against the destination if the attribute is not there.
        //
        // It SHOULD be: RoutePredicateHandlerMapping sets it when resolving the
        // handler, BEFORE the GlobalFilter chain starts. It is NOT set by
        // RouteToRequestUrlFilter (@Order 10000), which CONSUMES it to build the
        // destination URL. But that is a Spring Cloud Gateway internal, not a
        // contract guarantee: hence the check.
        anAuthenticatedRequest();
        assertThat(FilterSequence.steps()).contains("route-resolved-at-order-6");
    }

    @Test
    void ServiceAudienceFilter_runs_BEFORE_IdentityPropagationFilter() {
        // A non-negotiable invariant. The other way round, the destination would
        // receive identity headers injected from a token whose `aud` had not
        // been validated yet: anti-spoofing breaks.
        anAuthenticatedRequest();

        List<String> steps = FilterSequence.steps();
        assertThat(steps.indexOf("order-6")).isLessThan(steps.indexOf("order-7"));
    }

    @Test
    void OrganizationServiceGuard_runs_after_audience_and_before_identity_propagation() {
        String organizationId = "33333333-3333-4333-8333-333333333333";
        seedOrganizationStatus(redis, organizationId, "ACTIVE");
        String token = TokenFactory.service("cursos-service", "users-service", "users.profile.read",
                builder -> builder.claim("org_id", organizationId));
        client.get().uri("/api/users/profile/x")
                .header("Authorization", "Bearer " + token)
                .exchange().expectStatus().isNotFound();

        List<String> steps = FilterSequence.steps();
        assertThat(steps).contains("order-6", "organization-gate-before");
        assertThat(steps).doesNotContain("organization-gate-after", "order-7");
        assertThat(steps.indexOf("order-6")).isLessThan(steps.indexOf("organization-gate-before"));
    }

    @Test
    void InternalAuthzRouteGuard_runs_after_audience_validation() {
        client.get().uri("/api/users/internal/authz/users/123/permissions")
                .header("Authorization", "Bearer " + TokenFactory.service(
                        "course-service", "users-service", "users.authz.read"))
                .exchange().expectStatus().isOk();

        List<String> steps = FilterSequence.steps();
        assertThat(steps).contains("order-6", "internal-authz-after-scope", "organization-gate-before");
        assertThat(steps.indexOf("order-6")).isLessThan(steps.indexOf("internal-authz-after-scope"));
        assertThat(steps.indexOf("internal-authz-after-scope"))
                .isLessThan(steps.indexOf("organization-gate-before"));
    }

    @Test
    void assessment_transport_admits_after_identity_and_completes_after_the_response_body()
            throws InterruptedException {
        String token = TokenFactory.service("assessment-client", "practical-challenge-service", "assessment.git");
        client.get().uri("/api/practical-challenge/assessment/git/info/refs?service=git-upload-pack")
                .header("Authorization", "Bearer " + token)
                .exchange().expectStatus().isOk()
                .expectBody(String.class).isEqualTo("ok");

        // The client has the whole body, but the server finishes the chain (and releases
        // the permit) in a doFinally that runs concurrently with the client's last read:
        // wait for that signal instead of reading the sequence right away.
        assertThat(FilterSpies.chainComplete.await(10, TimeUnit.SECONDS))
                .as("the transport chain finishes after the response").isTrue();

        List<String> steps = FilterSequence.steps();
        assertThat(steps.indexOf("order-7")).isLessThan(steps.indexOf("caller-address-ready"));
        assertThat(steps.indexOf("caller-address-ready")).isLessThan(steps.indexOf("order-8"));
        assertThat(steps.indexOf("order-8")).isLessThan(steps.indexOf("admission-permit-present"));
        assertThat(steps.indexOf("admission-permit-present")).isLessThan(steps.indexOf("response-body-complete"));
        assertThat(steps.indexOf("response-body-complete")).isLessThan(steps.indexOf("transport-chain-complete"));
        AssessmentTransportAdmissionFilter.Permit permit = FilterSpies.OBSERVED_PERMIT.get();
        assertThat(permit).isNotNull();
        assertThat(permit.isReleased()).isTrue();
        FilterSequence.register("permit-released-after-body");
        assertThat(FilterSequence.steps()).containsSubsequence("response-body-complete", "transport-chain-complete",
                "permit-released-after-body");
    }

    @Test
    void assessment_revocation_runs_after_session_and_before_all_GlobalFilters() {
        anAuthenticatedAssessmentRequest(true);

        List<String> steps = FilterSequence.steps();
        // SessionGuard is order 0; the observer at order 1 runs only after it
        // has allowed the request to continue. AssessmentRevocationGuard is 5.
        assertThat(steps.indexOf("session-complete")).isLessThan(steps.indexOf("assessment-before"));
        assertThat(steps.indexOf("assessment-before")).isLessThan(steps.indexOf("assessment-after"));
        assertThat(steps.indexOf("assessment-after")).isLessThan(steps.indexOf("order-1"));
        assertThat(steps).contains("route-resolved-at-order-6");
        assertThat(steps.indexOf("order-6")).isLessThan(steps.indexOf("order-7"));
    }

    @Test
    void assessment_rejection_stops_before_the_next_WebFilter_and_GlobalFilters() {
        anAuthenticatedAssessmentRequest(false);

        List<String> steps = FilterSequence.steps();
        assertThat(steps).contains("assessment-before");
        assertThat(steps).doesNotContain("assessment-after");
        assertThat(steps).noneMatch(value -> value.startsWith("order-"));
    }

    @TestConfiguration
    static class FilterSpies {

        /** Permit captured from the actual exchange for the lifecycle observation. */
        private static final AtomicReference<AssessmentTransportAdmissionFilter.Permit> OBSERVED_PERMIT =
                new AtomicReference<>();

        /** Counted down when the transport chain has finished; replaced before every test. */
        private static volatile CountDownLatch chainComplete = new CountDownLatch(1);

        private static GlobalFilter spy(int order) {
            return ordered(order * 10 - 1, (ex, chain) -> {
                    FilterSequence.register("order-" + order);
                    if (order == 6 && ex.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR) != null) {
                        FilterSequence.register("route-resolved-at-order-6");
                    }
                    if (order == 1 && ex.getAttribute(PrivateRouteGuard.ATTR_JWT) == null) {
                        // Security already ran even if the attribute is not there
                        // yet: the @Order(4) guard sets it. See the other spy.
                        FilterSequence.register("jwt-not-yet-in-attribute");
                    }
                    return chain.filter(ex);
            });
        }

        @Bean GlobalFilter spy1() { return spy(1); }
        @Bean GlobalFilter spy2() { return spy(2); }
        @Bean GlobalFilter spy3() { return spy(3); }
        @Bean GlobalFilter spy4() { return spy(4); }
        @Bean GlobalFilter spy5() { return spy(5); }
        @Bean GlobalFilter spy6() { return spy(6); }
        @Bean GlobalFilter spy7() { return spy(7); }
        @Bean GlobalFilter spy8() { return spy(8); }

        @Bean
        GlobalFilter organizationGateBeforeSpy() {
            return ordered(64, (exchange, chain) -> {
                FilterSequence.register("organization-gate-before");
                return chain.filter(exchange);
            });
        }

        @Bean
        GlobalFilter internalAuthzScopeAfterSpy() {
            return ordered(62, (exchange, chain) -> {
                if (exchange.getRequest().getPath().value()
                        .startsWith("/api/users/internal/authz/")) {
                    FilterSequence.register("internal-authz-after-scope");
                }
                return chain.filter(exchange);
            });
        }

        @Bean
        GlobalFilter organizationGateAfterSpy() {
            return ordered(66, (exchange, chain) -> {
                FilterSequence.register("organization-gate-after");
                return chain.filter(exchange);
            });
        }

        @Bean
        GlobalFilter callerAddressSpy() {
            return ordered(76, (exchange, chain) -> {
                if (exchange.getAttribute(CallerAddressFilter.CALLER_ADDRESS_ATTRIBUTE) != null) {
                    FilterSequence.register("caller-address-ready");
                }
                return chain.filter(exchange);
            });
        }

        @Bean
        GlobalFilter admissionSpy() {
            return ordered(91, (exchange, chain) -> {
                Object value = exchange.getAttribute(AssessmentTransportAdmissionFilter.PERMIT_ATTRIBUTE);
                if (value instanceof AssessmentTransportAdmissionFilter.Permit permit) {
                    FilterSequence.register("admission-permit-present");
                    OBSERVED_PERMIT.set(permit);
                }
                return chain.filter(exchange);
            });
        }

        @Bean
        GlobalFilter responseLifecycleSpy() {
            return ordered(-3, (exchange, chain) -> {
                Route route = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
                if (route == null || !route.getMetadata().containsKey(AssessmentTransportRoutes.METADATA_KEY)) {
                    return chain.filter(exchange);
                }
                FilterSequence.register("transport-lifecycle-start");
                ServerHttpResponseDecorator response = new ServerHttpResponseDecorator(exchange.getResponse()) {
                    @Override
                    public Mono<Void> writeWith(Publisher<? extends DataBuffer> body) {
                        return super.writeWith(Flux.from(body)
                                .doOnComplete(() -> FilterSequence.register("response-body-complete")));
                    }

                    @Override
                    public Mono<Void> writeAndFlushWith(
                            Publisher<? extends Publisher<? extends DataBuffer>> body) {
                        return super.writeAndFlushWith(Flux.from(body).map(buffers -> Flux.from(buffers)
                                .doOnComplete(() -> FilterSequence.register("response-body-complete"))));
                    }
                };
                ServerWebExchange wrapped = exchange.mutate().response(response).build();
                return chain.filter(wrapped).doFinally(signal -> {
                    FilterSequence.register("transport-chain-complete");
                    chainComplete.countDown();
                });
            });
        }

        private static GlobalFilter ordered(int order,
                                            BiFunction<ServerWebExchange, GatewayFilterChain, Mono<Void>> filter) {
            return new OrderedSpy(order, filter);
        }

        private static final class OrderedSpy implements GlobalFilter, Ordered {

            private final int order;
            private final BiFunction<ServerWebExchange, GatewayFilterChain, Mono<Void>> filter;

            private OrderedSpy(int configuredOrder,
                               BiFunction<ServerWebExchange, GatewayFilterChain, Mono<Void>> delegate) {
                this.order = configuredOrder;
                this.filter = delegate;
            }

            @Override
            public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
                return filter.apply(exchange, chain);
            }

            @Override
            public int getOrder() {
                return order;
            }
        }

        /** A Security `WebFilter` records that the reactive chain already ran. */
        @Bean
        org.springframework.web.server.WebFilter securitySpy() {
            return (exchange, chain) -> chain.filter(exchange)
                    .doFirst(() -> FilterSequence.register("security"));
        }

        @Bean
        @Order(1)
        WebFilter sessionCompletionSpy() {
            return (exchange, chain) -> {
                FilterSequence.register("session-complete");
                return chain.filter(exchange);
            };
        }

        @Bean
        @Order(4)
        WebFilter assessmentBeforeSpy() {
            return (exchange, chain) -> {
                FilterSequence.register("assessment-before");
                return chain.filter(exchange);
            };
        }

        @Bean
        @Order(6)
        WebFilter assessmentAfterSpy() {
            return (exchange, chain) -> {
                FilterSequence.register("assessment-after");
                return chain.filter(exchange);
            };
        }
    }
}
