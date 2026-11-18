package ar.edu.utn.frc.tup.p4.apigateway.filters;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.GatewayRoutingProperties;
import ar.edu.utn.frc.tup.p4.apigateway.config.properties.OrganizationProperties;
import ar.edu.utn.frc.tup.p4.apigateway.constants.ErrorTypes;
import ar.edu.utn.frc.tup.p4.apigateway.repository.OrganizationStateRepository;
import ar.edu.utn.frc.tup.p4.apigateway.repository.OrganizationStateRepository.OrganizationState;
import ar.edu.utn.frc.tup.p4.apigateway.web.ProblemWriter;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.slf4j.LoggerFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.HttpMethod;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.security.oauth2.jwt.Jwt;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OrganizationServiceGuardTest {

    private static final String ORG_ID = "33333333-3333-4333-8333-333333333333";
    private static final String OTHER_ORG_ID = "44444444-4444-4444-8444-444444444444";
    private static final String USERS_PATH = "/api/users/profile/x";

    @ParameterizedTest
    @ValueSource(strings = {
            "/api/llm/admin/consumption", "/api/notifications/admin/notification-categories",
            "/api/backoffice/audit", "/api/users/platform/organizations", "/api/users/me",
            "/api/users/auth/password/change", "/api/users/permissions/catalogue"
    })
    void a_platform_user_without_an_organization_reaches_configured_platform_paths(String path) {
        GuardResult result = invoke(path, userToken(null), null, enabledUsers());

        assertThat(result.chained()).isTrue();
    }

    @Test
    void a_platform_user_without_an_organization_reaches_the_platform_summary_export() {
        GuardResult result = invoke(HttpMethod.POST,
                "/api/backoffice/platform/organizations/" + ORG_ID + "/summary-exports",
                userToken(null), null, enabledBackoffice());

        assertThat(result.chained()).isTrue();
    }

    @Test
    void a_platform_user_without_an_organization_is_rejected_on_the_tenant_report_exports() {
        GuardResult result = invoke(HttpMethod.POST, "/api/backoffice/reports/exports",
                userToken(null), null, enabledBackoffice());

        assertThat(result.chained()).isFalse();
        assertThat(result.status()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void an_agent_without_an_organization_is_rejected_on_a_tenant_route() {
        GuardResult result = invoke(USERS_PATH, agentToken(null), null, enabledUsers());

        assertThat(result.chained()).isFalse();
        assertThat(result.status()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(result.body()).contains(ErrorTypes.ORGANIZATION_REQUIRED.toString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/users/me", "/api/users/platform/organizations", "/api/llm/admin/consumption"})
    void an_agent_without_an_organization_is_rejected_even_on_platform_routes(String path) {
        GuardResult result = invoke(path, agentToken(null), null, enabledUsers());

        assertThat(result.chained()).isFalse();
        assertThat(result.status()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(result.body()).contains(ErrorTypes.ORGANIZATION_REQUIRED.toString());
    }

    @Test
    void an_agent_with_a_malformed_organization_is_rejected_as_not_authenticated() {
        GuardResult result = invoke(USERS_PATH, agentToken("not-a-uuid"), null, enabledUsers());

        assertThat(result.chained()).isFalse();
        assertThat(result.status()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void an_agent_with_an_active_organization_reaches_the_destination() {
        GuardResult result = invoke(USERS_PATH, agentToken(ORG_ID), new OrganizationState.Active(), enabledUsers());

        assertThat(result.chained()).isTrue();
    }

    @Test
    void an_agent_of_a_suspended_organization_is_rejected() {
        GuardResult result = invoke(USERS_PATH, agentToken(ORG_ID), new OrganizationState.Suspended(), enabledUsers());

        assertThat(result.chained()).isFalse();
        assertThat(result.status()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void a_service_without_an_organization_reaches_an_orgless_authz_route() {
        GuardResult result = invoke("/api/users/internal/authz/users/1/permissions",
                serviceToken(null), null, enabledUsers());

        assertThat(result.chained()).isTrue();
    }

    @Test
    void a_service_without_an_organization_reaches_a_global_parameter_get() {
        GuardResult result = invoke("/api/backoffice/parameters/definitions/credit",
                serviceToken(null), null, enabledUsers());

        assertThat(result.chained()).isTrue();
    }

    @Test
    void a_person_token_is_rejected_on_a_service_internal_route() {
        GuardResult result = invoke("/api/llm/internal/credit-purchases",
                userToken(ORG_ID), new OrganizationState.Active(), enabledLlm());

        assertThat(result.chained()).isFalse();
        assertThat(result.status()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(result.body()).contains(ErrorTypes.ACCESS_DENIED.toString());
    }

    @Test
    void a_service_without_an_organization_is_rejected_on_a_service_internal_route() {
        GuardResult result = invoke("/api/llm/internal/credit-purchases",
                serviceToken(null), null, enabledLlm());

        assertOrganizationRequired(result);
    }

    @Test
    void the_effective_parameter_get_stays_tenant_scoped() {
        GuardResult result = invoke(HttpMethod.GET, "/api/backoffice/parameters/course-defaults/effective",
                serviceToken(null), null, enabledUsers());

        assertOrganizationRequired(result);
    }

    @Test
    void parameter_writes_stay_tenant_scoped() {
        GuardResult result = invoke(HttpMethod.PUT, "/api/backoffice/parameters/course-defaults/final-exam",
                serviceToken(null), null, enabledUsers());

        assertOrganizationRequired(result);
    }

    @Test
    void a_service_without_an_organization_is_rejected_on_a_tenant_route() {
        GuardResult result = invoke(USERS_PATH, serviceToken(null), null, enabledUsers());

        assertThat(result.chained()).isFalse();
        assertThat(result.status()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(result.body()).contains(ErrorTypes.ORGANIZATION_REQUIRED.toString());
    }

    @Test
    void an_active_service_organization_with_no_query_reaches_the_destination() {
        GuardResult result = invoke(USERS_PATH, serviceToken(ORG_ID), new OrganizationState.Active(), enabledUsers());

        assertThat(result.chained()).isTrue();
    }

    @Test
    void an_equal_query_organization_reaches_the_destination() {
        GuardResult result = invoke(USERS_PATH + "?organization_id=" + ORG_ID,
                serviceToken(ORG_ID), new OrganizationState.Active(), enabledUsers());

        assertThat(result.chained()).isTrue();
    }

    @Test
    void a_different_query_organization_is_rejected_before_reading_redis() {
        OrganizationStateRepository states = mock(OrganizationStateRepository.class);
        GuardResult result = invoke(USERS_PATH + "?organization_id=" + OTHER_ORG_ID,
                serviceToken(ORG_ID), null, enabledUsers(), states);

        assertThat(result.chained()).isFalse();
        assertThat(result.status()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(result.body()).contains(ErrorTypes.ORGANIZATION_MISMATCH.toString());
        verify(states, never()).findOrganizationState(ORG_ID);
    }

    @Test
    void a_malformed_query_organization_is_bad_request() {
        GuardResult result = invoke(USERS_PATH + "?organization_id=not-a-uuid",
                serviceToken(ORG_ID), null, enabledUsers());

        assertThat(result.chained()).isFalse();
        assertThat(result.status()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void a_repeated_query_organization_is_bad_request() {
        GuardResult result = invoke(USERS_PATH + "?organization_id=" + ORG_ID
                        + "&organization_id=" + ORG_ID,
                serviceToken(ORG_ID), null, enabledUsers());

        assertThat(result.chained()).isFalse();
        assertThat(result.status()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void a_user_query_cannot_replace_the_organization_from_its_token() {
        GuardResult result = invoke(USERS_PATH + "?organization_id=" + OTHER_ORG_ID,
                userToken(ORG_ID), null, enabledUsers());

        assertThat(result.chained()).isFalse();
        assertThat(result.status()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(result.body()).contains(ErrorTypes.ORGANIZATION_MISMATCH.toString());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/api/practical-challenge/assessment/git/info/refs",
            "/api/practical-challenge/assessment/ingest"
    })
    void assessment_transport_paths_are_orgless(String path) {
        GuardResult result = invoke(path, serviceToken(null), null, enabledUsers());

        assertThat(result.chained()).isTrue();
    }

    @Test
    void suspended_organization_remains_unauthorized() {
        GuardResult result = invoke(USERS_PATH, serviceToken(ORG_ID), new OrganizationState.Suspended(), enabledUsers());

        assertThat(result.chained()).isFalse();
        assertThat(result.status()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void unavailable_organization_status_remains_service_unavailable() {
        GuardResult result = invoke(USERS_PATH, serviceToken(ORG_ID),
                new OrganizationState.Unavailable(new IllegalStateException("Redis unavailable")), enabledUsers());

        assertThat(result.chained()).isFalse();
        assertThat(result.status()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    }

    @Test
    void an_active_organization_without_the_service_in_its_matrix_remains_not_found() {
        GuardResult result = invoke(USERS_PATH, serviceToken(ORG_ID),
                new OrganizationState.Active(), new OrganizationProperties(Map.of(), List.of()));

        assertThat(result.chained()).isFalse();
        assertThat(result.status()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void a_public_route_keeps_the_existing_public_classification() {
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.post("/api/users/public/auth/token"));
        exchange.getAttributes().put(PublicRouteGuard.ATTR_IS_PUBLIC, true);
        AtomicBoolean chained = new AtomicBoolean();
        OrganizationServiceGuard guard = guard(enabledUsers(), mock(OrganizationStateRepository.class));

        StepVerifier.create(guard.filter(exchange, ignored -> {
            chained.set(true);
            return Mono.empty();
        })).verifyComplete();

        assertThat(chained).isTrue();
    }

    private ListAppender<ILoggingEvent> captured;

    @BeforeEach
    void captureLogs() {
        captured = new ListAppender<>();
        captured.start();
        Logger guardLogger = (Logger) LoggerFactory.getLogger(OrganizationServiceGuard.class);
        guardLogger.setLevel(ch.qos.logback.classic.Level.DEBUG);
        guardLogger.addAppender(captured);
    }

    @AfterEach
    void detachLogs() {
        Logger guardLogger = (Logger) LoggerFactory.getLogger(OrganizationServiceGuard.class);
        guardLogger.detachAppender(captured);
        guardLogger.setLevel(null);
    }

    @Test
    void the_log_line_carries_the_reason_organization_and_segment() {
        diagnosed(new OrganizationState.Suspended(), enabledUsers(), true);

        assertThat(captured.list).hasSize(1);
        assertThat(captured.list.getFirst().getKeyValuePairs())
                .extracting(pair -> pair.key + "=" + pair.value)
                .containsExactlyInAnyOrder("reason=suspended", "organization_id=" + ORG_ID, "segment=users");
    }

    @Test
    void the_console_pattern_renders_the_structured_fields() throws Exception {
        String xml = java.nio.file.Files.readString(java.nio.file.Path.of("src/main/resources/logback-spring.xml"));
        String pattern = xml.replaceAll("(?s).*<pattern>(.*)</pattern>.*", "$1");
        var context = new ch.qos.logback.classic.LoggerContext();
        var layout = new ch.qos.logback.classic.PatternLayout();
        layout.setContext(context);
        layout.setPattern(pattern.replace("${appName:-}", "gateway"));
        layout.start();
        diagnosed(new OrganizationState.Suspended(), enabledUsers(), true);

        String line = layout.doLayout(captured.list.getFirst());

        assertThat(line).contains("reason=\"suspended\"", "organization_id=\"" + ORG_ID + "\"", "segment=\"users\"");
    }

    @Test
    void suspended_organization_records_its_reason_and_keeps_the_response() {
        Diagnosed result = diagnosed(new OrganizationState.Suspended(), enabledUsers(), true);

        assertThat(result.status()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(result.rejections("suspended")).isEqualTo(1);
    }

    @Test
    void missing_status_records_its_reason_and_keeps_the_retry_after() {
        Diagnosed result = diagnosed(new OrganizationState.Unavailable(new OrganizationStateRepository.StatusMissingException()),
                enabledUsers(), true);

        assertThat(result.status()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(result.retryAfter()).isEqualTo("5");
        assertThat(result.rejections("status-missing")).isEqualTo(1);
    }

    @Test
    void a_redis_failure_records_status_error_and_logs_the_cause() {
        Diagnosed result = diagnosed(new OrganizationState.Unavailable(new IllegalStateException("redis down")),
                enabledUsers(), true);

        assertThat(result.status()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(result.retryAfter()).isEqualTo("5");
        assertThat(result.rejections("status-error")).isEqualTo(1);
        assertThat(result.rejections("status-missing")).isZero();
        assertThat(captured.list.getFirst().getKeyValuePairs())
                .extracting(pair -> pair.key + "=" + pair.value)
                .contains("cause=IllegalStateException: redis down");
    }

    @Test
    void disabled_service_records_its_reason_and_keeps_the_generic_not_found() {
        Diagnosed result = diagnosed(new OrganizationState.Active(), new OrganizationProperties(Map.of(), List.of()),
                true);

        assertThat(result.status()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(result.body()).contains("The requested route does not exist.");
        assertThat(result.rejections("service-disabled")).isEqualTo(1);
    }

    @Test
    void an_unresolved_segment_records_its_reason_and_keeps_the_generic_not_found() {
        Diagnosed result = diagnosed(new OrganizationState.Active(), enabledUsers(), false);

        assertThat(result.status()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(result.body()).contains("The requested route does not exist.");
        assertThat(result.rejections("segment-unresolved")).isEqualTo(1);
        assertThat(result.totalRejections()).isEqualTo(1);
        assertThat(captured.list.getFirst().getKeyValuePairs())
                .extracting(pair -> pair.key + "=" + pair.value).contains("segment=unknown");
    }

    @Test
    void an_unclassified_route_with_a_resolved_segment_records_route_unknown() {
        var noClasses = new GatewayRoutingProperties(List.of("users-service"), "-service", "/api",
                new GatewayRoutingProperties.OrganizationRouteClasses(List.of(), List.of(), List.of(), List.of()));

        Diagnosed result = diagnosed(new OrganizationState.Active(), enabledUsers(), true,
                serviceToken(ORG_ID), noClasses);

        assertThat(result.status()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(result.body()).contains("The requested route does not exist.");
        assertThat(result.rejections("route-unknown")).isEqualTo(1);
        assertThat(result.totalRejections()).isEqualTo(1);
        assertThat(captured.list.getFirst().getKeyValuePairs())
                .extracting(pair -> pair.key + "=" + pair.value)
                .containsExactlyInAnyOrder("reason=route-unknown", "organization_id=" + ORG_ID, "segment=users");
    }

    @Test
    void a_user_without_an_organization_on_a_tenant_route_is_counted_without_an_organization_field() {
        Diagnosed result = diagnosed(new OrganizationState.Active(), enabledUsers(), true, userToken(null),
                new GatewayRoutingProperties(List.of("users-service"), "-service", "/api"));

        assertThat(result.status()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(result.rejections("organization-claim-missing")).isEqualTo(1);
        assertThat(result.totalRejections()).isEqualTo(1);
        assertThat(captured.list.getFirst().getKeyValuePairs())
                .extracting(pair -> pair.key).doesNotContain("organization_id");
    }

    @Test
    void repeated_warning_rejections_drop_to_debug_after_the_first() {
        OrganizationState down = new OrganizationState.Unavailable(new IllegalStateException("redis down"));
        OrganizationStateRepository states = mock(OrganizationStateRepository.class);
        when(states.findOrganizationState(ORG_ID)).thenReturn(Mono.just(down));
        OrganizationServiceGuard routeGuard = guard(enabledUsers(), states);

        for (int i = 0; i < 3; i++) {
            var exchange = MockServerWebExchange.from(MockServerHttpRequest.get(USERS_PATH));
            exchange.getAttributes().put(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR,
                    Route.async().id("users").predicate(ignored -> true)
                            .uri(URI.create("lb://users-service")).build());
            exchange.getAttributes().put(PrivateRouteGuard.ATTR_JWT, serviceToken(ORG_ID));
            StepVerifier.create(routeGuard.filter(exchange, ignored -> Mono.empty())).verifyComplete();
        }

        assertThat(captured.list).extracting(ILoggingEvent::getLevel)
                .containsExactly(ch.qos.logback.classic.Level.WARN, ch.qos.logback.classic.Level.DEBUG,
                        ch.qos.logback.classic.Level.DEBUG);
    }

    @Test
    void every_reason_counter_exists_at_zero_before_any_rejection() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        new OrganizationServiceGuard(enabledUsers(), new GatewayRoutingProperties(List.of("users-service"),
                "-service", "/api"), mock(OrganizationStateRepository.class), new ProblemWriter(), registry);

        assertThat(registry.find("gateway.organization.service.guard.rejections").counters())
                .extracting(c -> c.getId().getTag("reason"))
                .containsExactlyInAnyOrder("status-missing", "status-error", "suspended", "service-disabled",
                        "route-unknown", "segment-unresolved", "organization-claim-missing");
    }

    private static Diagnosed diagnosed(OrganizationState state, OrganizationProperties organizations,
                                       boolean routeKnown) {
        return diagnosed(state, organizations, routeKnown, serviceToken(ORG_ID),
                new GatewayRoutingProperties(List.of("users-service"), "-service", "/api"));
    }

    private static Diagnosed diagnosed(OrganizationState state, OrganizationProperties organizations,
                                       boolean routeKnown, Jwt jwt, GatewayRoutingProperties routingProperties) {
        OrganizationStateRepository states = mock(OrganizationStateRepository.class);
        when(states.findOrganizationState(ORG_ID)).thenReturn(Mono.just(state));
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        OrganizationServiceGuard routeGuard = new OrganizationServiceGuard(organizations, routingProperties, states,
                new ProblemWriter(), registry);
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.get(USERS_PATH));
        if (routeKnown) {
            exchange.getAttributes().put(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR,
                    Route.async().id("users").predicate(ignored -> true)
                            .uri(URI.create("lb://users-service")).build());
        }
        exchange.getAttributes().put(PrivateRouteGuard.ATTR_JWT, jwt);

        StepVerifier.create(routeGuard.filter(exchange, ignored -> Mono.empty())).verifyComplete();

        return new Diagnosed(exchange.getResponse().getStatusCode(),
                exchange.getResponse().getBodyAsString().block(),
                exchange.getResponse().getHeaders().getFirst(HttpHeaders.RETRY_AFTER), registry);
    }

    private static OrganizationProperties enabledUsers() {
        return new OrganizationProperties(Map.of(), List.of("users"));
    }

    private static OrganizationProperties enabledBackoffice() {
        return new OrganizationProperties(Map.of(), List.of("backoffice"));
    }

    private static OrganizationProperties enabledLlm() {
        return new OrganizationProperties(Map.of(), List.of("llm"));
    }

    private static Jwt agentToken(String organizationId) {
        Jwt.Builder builder = Jwt.withTokenValue("token").header("alg", "none")
                .subject("5d2f6a1e-0c4b-4f3a-9d7e-2b1c8a9e7f10").claim("type", "agent")
                .claim("roles", List.of("PROFESSOR")).claim("scope", "agent.read");
        if (organizationId != null) {
            builder.claim("org_id", organizationId);
        }
        return builder.build();
    }

    private static Jwt serviceToken(String organizationId) {
        Jwt.Builder builder = Jwt.withTokenValue("token").header("alg", "none")
                .subject("course-service").claim("type", "service").claim("roles", List.of("MS"))
                .claim("scope", "users.profile.read");
        if (organizationId != null) {
            builder.claim("org_id", organizationId);
        }
        return builder.build();
    }

    private static Jwt userToken(String organizationId) {
        Jwt.Builder builder = Jwt.withTokenValue("token").header("alg", "none")
                .subject("person-1").claim("type", "user").claim("roles", List.of("ADMIN"));
        if (organizationId != null) {
            builder.claim("org_id", organizationId);
        }
        return builder.build();
    }

    private static GuardResult invoke(String path, Jwt jwt, OrganizationState state,
                                      OrganizationProperties organizations) {
        OrganizationStateRepository states = mock(OrganizationStateRepository.class);
        return invoke(path, jwt, state, organizations, states);
    }

    private static GuardResult invoke(String path, Jwt jwt, OrganizationState state,
                                      OrganizationProperties organizations, OrganizationStateRepository states) {
        return invoke(HttpMethod.GET, path, jwt, state, organizations, states);
    }

    private static GuardResult invoke(HttpMethod method, String path, Jwt jwt, OrganizationState state,
                                      OrganizationProperties organizations) {
        return invoke(method, path, jwt, state, organizations, mock(OrganizationStateRepository.class));
    }

    private static GuardResult invoke(HttpMethod method, String path, Jwt jwt, OrganizationState state,
                                      OrganizationProperties organizations, OrganizationStateRepository states) {
        if (state != null) {
            when(states.findOrganizationState(ORG_ID)).thenReturn(Mono.just(state));
        }
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.method(method, path).build());
        exchange.getAttributes().put(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR,
                Route.async().id("users").predicate(ignored -> true)
                        .uri(URI.create("lb://users-service")).build());
        exchange.getAttributes().put(PrivateRouteGuard.ATTR_JWT, jwt);
        AtomicBoolean chained = new AtomicBoolean();

        StepVerifier.create(guard(organizations, states).filter(exchange, ignored -> {
            chained.set(true);
            return Mono.empty();
        })).verifyComplete();

        HttpStatusCode status = exchange.getResponse().getStatusCode();
        String body = chained.get() ? "" : exchange.getResponse().getBodyAsString().block();
        return new GuardResult(chained.get(), status, body);
    }

    private static void assertOrganizationRequired(GuardResult result) {
        assertThat(result.chained()).isFalse();
        assertThat(result.status()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(result.body()).contains(ErrorTypes.ORGANIZATION_REQUIRED.toString());
    }

    private static OrganizationServiceGuard guard(OrganizationProperties organizations,
                                                   OrganizationStateRepository states) {
        return new OrganizationServiceGuard(organizations,
                new GatewayRoutingProperties(List.of("users-service"), "-service", "/api"), states,
                new ProblemWriter(), new SimpleMeterRegistry());
    }

    private record Diagnosed(HttpStatusCode status, String body, String retryAfter, SimpleMeterRegistry registry) {

        private int totalRejections() {
            return (int) registry.find("gateway.organization.service.guard.rejections").counters().stream()
                    .mapToDouble(io.micrometer.core.instrument.Counter::count).sum();
        }

        private int rejections(String reason) {
            var counter = registry.find("gateway.organization.service.guard.rejections").tag("reason", reason)
                    .counter();
            return counter == null ? 0 : (int) counter.count();
        }
    }

    private record GuardResult(boolean chained, HttpStatusCode status, String body) {
    }
}
