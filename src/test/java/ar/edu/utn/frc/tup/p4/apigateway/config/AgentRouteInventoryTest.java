package ar.edu.utn.frc.tup.p4.apigateway.config;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.AgentProperties;
import ar.edu.utn.frc.tup.p4.apigateway.config.properties.GatewayRoutingProperties;
import ar.edu.utn.frc.tup.p4.apigateway.filters.AgentAllowlistFilter;
import ar.edu.utn.frc.tup.p4.apigateway.filters.PrivateRouteGuard;
import ar.edu.utn.frc.tup.p4.apigateway.support.AgentJwts;
import ar.edu.utn.frc.tup.p4.apigateway.support.AgentRoutesFile;
import ar.edu.utn.frc.tup.p4.apigateway.web.ProblemWriter;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.cloud.gateway.route.RouteDefinition;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpMethod;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.URI;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Inventory of the agent allowlist: every service the gateway can route to is
 * classified for the agent, the shipped file is exactly the v1 table of
 * P0-route-inventory.md, and everything the gateway configuration knows about
 * and the table does not allow is denied.
 */
class AgentRouteInventoryTest {

    /** The thirteen services of GATEWAY_ALLOWLIST (compose platform.env) and what the agent may use of each. */
    private static final Map<String, String> CLASSIFICATION = Map.ofEntries(
            Map.entry("course", "partial"),
            Map.entry("theoretical-challenge", "partial"),
            Map.entry("engine-challenge", "partial"),
            Map.entry("practical-challenge", "partial"),
            Map.entry("users", "deny"),
            Map.entry("notifications", "deny"),
            Map.entry("roadmap", "deny"),
            Map.entry("market", "partial"),
            Map.entry("llm", "deny"),
            Map.entry("backoffice", "deny"),
            Map.entry("accounting", "deny"),
            Map.entry("sandbox", "deny"),
            Map.entry("community", "deny"));

    private static final List<String> GATEWAY_SERVICE_IDS = CLASSIFICATION.keySet().stream()
            .map(segment -> segment + "-service").sorted().toList();

    private static final Set<String> V1_WRITES = Set.of(
            "POST /api/course/course-cohorts",
            "POST /api/course/course-cohorts/{courseCohortId}/clone",
            "POST /api/course/course-cohorts/{courseCohortId}/sections",
            "POST /api/course/course-cohorts/{courseCohortId}/contents",
            "POST /api/course/course-imports",
            "PUT /api/theoretical-challenge/courses/{cohortId}/quiz-draft",
            "POST /api/theoretical-challenge/items",
            "POST /api/theoretical-challenge/contents",
            "POST /api/engine-challenge/challenges",
            "POST /api/practical-challenge/evaluation-rubric/validate",
            "POST /api/market/courses/{courseId}/catalog/manage",
            "POST /api/market/courses/{courseId}/chests",
            "POST /api/market/courses/{courseId}/goals",
            "POST /api/market/courses/{courseId}/auctions/drafts");


    private static final List<AgentProperties.Route> ROUTES = AgentRoutesFile.routes();

    private final AgentAllowlistFilter filter = new AgentAllowlistFilter(AgentRoutesFile.properties(),
            new ProblemWriter(Clock.systemUTC()));

    private static String segmentOf(String path) {
        return path.split("/")[2];
    }

    private static String concrete(String template) {
        return template.replaceAll("\\{[^/}]+}", "1").replace("**", "x/y").replace("*", "x");
    }

    private boolean allowed(HttpMethod method, String path, String scope) {
        return allowed(MockServerHttpRequest.method(method, URI.create(path)).build(), scope);
    }

    private boolean allowed(MockServerHttpRequest request, String scope) {
        MockServerWebExchange exchange = MockServerWebExchange.from(request);
        exchange.getAttributes().put(PrivateRouteGuard.ATTR_JWT, AgentJwts.valid(scope));
        AtomicBoolean chained = new AtomicBoolean();
        filter.filter(exchange, e -> {
            chained.set(true);
            return Mono.empty();
        }).block();
        return chained.get();
    }

    private static final String ALL_SCOPES = "agent.read agent.draft agent.rubric.write agent.roster.read";

    private static final String ROSTER_SCOPE = "agent.roster.read";

    /** The only route that names people; it alone answers to agent.roster.read. */
    private static final String ROSTER_ROUTE = "GET /api/course/course-cohorts/{courseCohortId}/roster";

    private record ManifestRow(String method, String path, String scope, String decision, String reason) {
    }

    private static List<ManifestRow> manifest() {
        try (var in = AgentRouteInventoryTest.class.getResourceAsStream("/agent-route-inventory.json")) {
            var tree = new com.fasterxml.jackson.databind.ObjectMapper().readTree(in);
            List<ManifestRow> rows = new ArrayList<>();
            tree.get("routes").forEach(n -> rows.add(new ManifestRow(n.get("method").asText(),
                    n.get("path").asText(), n.get("scope").isNull() ? null : n.get("scope").asText(),
                    n.get("decision").asText(), n.has("reason") ? n.get("reason").asText() : "")));
            return rows;
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void the_allowlist_file_and_the_versioned_manifest_describe_exactly_the_same_allowed_rows() {
        Set<String> inFile = ROUTES.stream().map(r -> r.method() + " " + r.path() + " " + r.scope())
                .collect(Collectors.toCollection(TreeSet::new));
        Set<String> allowedInManifest = manifest().stream().filter(r -> "allow".equals(r.decision()))
                .map(r -> r.method() + " " + r.path() + " " + r.scope())
                .collect(Collectors.toCollection(TreeSet::new));

        assertThat(inFile).as("entries in the allowlist that the manifest does not allow")
                .isSubsetOf(allowedInManifest);
        assertThat(allowedInManifest).as("manifest rows marked allow that the allowlist lacks")
                .isSubsetOf(inFile);
        assertThat(inFile).hasSize(allowedInManifest.size());
    }

    @Test
    void the_v1_shape_holds_reads_are_read_scoped_and_writes_stay_in_draft() {
        Map<String, Long> perSegment = ROUTES.stream()
                .collect(Collectors.groupingBy(r -> segmentOf(r.path()), Collectors.counting()));
        Map<String, Long> perSegmentInManifest = manifest().stream().filter(r -> "allow".equals(r.decision()))
                .collect(Collectors.groupingBy(r -> segmentOf(r.path()), Collectors.counting()));
        assertThat(perSegment).isEqualTo(perSegmentInManifest);
        Set<String> writes = ROUTES.stream().filter(r -> !"GET".equals(r.method()))
                .map(r -> r.method() + " " + r.path()).collect(Collectors.toSet());
        assertThat(writes).isEqualTo(V1_WRITES);
        assertThat(ROUTES).filteredOn(r -> "GET".equals(r.method()))
                .filteredOn(r -> !ROSTER_ROUTE.equals(r.method() + " " + r.path()))
                .extracting(AgentProperties.Route::scope).containsOnly("agent.read");
        assertThat(ROUTES).filteredOn(r -> ROSTER_SCOPE.equals(r.scope()))
                .extracting(r -> r.method() + " " + r.path()).containsExactly(ROSTER_ROUTE);
        assertThat(ROUTES).extracting(AgentProperties.Route::scope).doesNotContain("agent.rubric.write");
        assertThat(ROUTES).extracting(AgentProperties.Route::method).doesNotContain("DELETE", "PATCH");
        assertThat(ROUTES).filteredOn(r -> "GET".equals(r.method())).extracting(AgentProperties.Route::path)
                .as("the plain cohort listing is service-only").doesNotContain("/api/course/course-cohorts");
        assertThat(ROUTES).extracting(AgentProperties.Route::path).noneMatch(p -> p.startsWith("/api/users"));
    }

    @Test
    void the_phase_1_aggregates_are_reads_and_the_cohort_clone_is_a_capped_draft_write() {
        String cohort = "/api/course/course-cohorts/0b1c2d3e-0000-4000-8000-000000000001";
        assertThat(allowed(HttpMethod.GET, cohort + "/summary", "agent.read")).isTrue();
        assertThat(allowed(HttpMethod.GET, "/api/theoretical-challenge/courses/x1/summary", "agent.read")).isTrue();
        assertThat(allowed(HttpMethod.GET, "/api/engine-challenge/courses/x1/grades/summary", "agent.read"))
                .isTrue();
        assertThat(allowed(HttpMethod.GET, "/api/engine-challenge/courses/x1/grades/summary", "agent.draft"))
                .isFalse();

        MockServerHttpRequest.BodyBuilder clone = MockServerHttpRequest.post(cohort + "/clone");
        assertThat(allowed(clone.header("Content-Length", "65536").build(), "agent.draft")).isTrue();
        assertThat(allowed(MockServerHttpRequest.post(cohort + "/clone").header("Content-Length", "65537").build(),
                "agent.draft")).isFalse();
        assertThat(allowed(MockServerHttpRequest.post(cohort + "/clone").header("Content-Length", "10").build(),
                "agent.read")).isFalse();
        assertThat(allowed(MockServerHttpRequest.post(cohort + "/clone").build(), "agent.draft")).isFalse();
    }

    @Test
    void each_phase_1_aggregate_is_denied_to_every_scope_but_read() {
        List<String> aggregates = List.of(
                "/api/course/course-cohorts/0b1c2d3e-0000-4000-8000-000000000001/summary",
                "/api/theoretical-challenge/courses/x1/summary",
                "/api/engine-challenge/courses/x1/grades/summary");
        for (String path : aggregates) {
            assertThat(allowed(HttpMethod.GET, path, "agent.read")).as("read on %s", path).isTrue();
            assertThat(allowed(HttpMethod.GET, path, "agent.draft")).as("draft on %s", path).isFalse();
            assertThat(allowed(HttpMethod.GET, path, "agent.rubric.write"))
                    .as("rubric.write on %s", path).isFalse();
            assertThat(allowed(HttpMethod.GET, path, "agent.other")).as("unknown scope on %s", path).isFalse();
            for (HttpMethod method : List.of(HttpMethod.POST, HttpMethod.PUT, HttpMethod.PATCH,
                    HttpMethod.DELETE)) {
                assertThat(allowed(method, path, ALL_SCOPES)).as("%s %s", method, path).isFalse();
            }
        }
    }

    @Test
    void the_student_roster_answers_only_to_its_own_scope_and_only_to_get() {
        String roster = "/api/course/course-cohorts/0b1c2d3e-0000-4000-8000-000000000001/roster";
        assertThat(allowed(HttpMethod.GET, roster, ROSTER_SCOPE)).isTrue();
        assertThat(allowed(HttpMethod.GET, roster, "agent.read " + ROSTER_SCOPE)).isTrue();
        for (String scope : List.of("agent.read", "agent.draft", "agent.rubric.write", "agent.read agent.draft",
                "agent.read agent.draft agent.rubric.write", "agent.other")) {
            assertThat(allowed(HttpMethod.GET, roster, scope)).as("scope %s", scope).isFalse();
        }
        for (HttpMethod method : List.of(HttpMethod.POST, HttpMethod.PUT, HttpMethod.PATCH, HttpMethod.DELETE)) {
            assertThat(allowed(MockServerHttpRequest.method(method, URI.create(roster))
                    .header("Content-Length", "2").build(), ALL_SCOPES)).as("%s on the roster", method).isFalse();
        }
        for (String neighbour : List.of(roster + "/x", roster.replace("/roster", "/participants"),
                roster.replace("/roster", "/students"))) {
            assertThat(allowed(HttpMethod.GET, neighbour, ALL_SCOPES)).as(neighbour).isFalse();
        }
        // agent.roster.read opens nothing else: every other listed route is denied with it alone.
        for (AgentProperties.Route route : ROUTES) {
            if (!ROSTER_ROUTE.equals(route.method() + " " + route.path())) {
                assertThat(allowed(MockServerHttpRequest.method(HttpMethod.valueOf(route.method()),
                        URI.create(concrete(route.path()))).header("Content-Length", "2").build(), ROSTER_SCOPE))
                        .as("%s %s with the roster scope only", route.method(), route.path()).isFalse();
            }
        }
    }

    @Test
    void the_cohort_clone_accepts_only_post_with_draft_and_a_capped_content_length() {
        String clone = "/api/course/course-cohorts/0b1c2d3e-0000-4000-8000-000000000001/clone";
        assertThat(allowed(MockServerHttpRequest.post(clone).header("Content-Length", "0").build(), "agent.draft"))
                .isTrue();
        for (String scope : List.of("agent.rubric.write", "agent.other")) {
            assertThat(allowed(MockServerHttpRequest.post(clone).header("Content-Length", "10").build(), scope))
                    .as("scope %s", scope).isFalse();
        }
        for (HttpMethod method : List.of(HttpMethod.GET, HttpMethod.PUT, HttpMethod.PATCH, HttpMethod.DELETE)) {
            assertThat(allowed(MockServerHttpRequest.method(method, URI.create(clone))
                    .header("Content-Length", "10").build(), ALL_SCOPES)).as("%s on the clone", method).isFalse();
        }
    }

    @Test
    void every_deny_row_of_the_manifest_is_denied_with_every_scope() {
        List<ManifestRow> denied = manifest().stream().filter(r -> "deny".equals(r.decision())).toList();
        assertThat(denied).hasSizeGreaterThan(50);
        for (ManifestRow row : denied) {
            assertThat(allowed(HttpMethod.valueOf(row.method()), row.path(), ALL_SCOPES))
                    .as("%s %s (%s)", row.method(), row.path(), row.reason()).isFalse();
        }
    }

    @Test
    void every_route_the_gateway_can_route_to_is_classified_for_the_agent() {
        GatewayRoutingProperties props = new GatewayRoutingProperties(GATEWAY_SERVICE_IDS, "-service", "/api");
        List<RouteDefinition> definitions = new AllowlistRouteLocator(props).allowlistRouteDefinitions()
                .getRouteDefinitions().collectList().block();
        Set<String> routedSegments = definitions.stream()
                .map(d -> props.serviceIdToPathSegment(d.getUri().getHost())).collect(Collectors.toSet());

        assertThat(routedSegments).as("a service added to the gateway must be classified here first")
                .isSubsetOf(CLASSIFICATION.keySet());
        for (String segment : routedSegments) {
            Set<String> listed = ROUTES.stream().map(r -> segmentOf(r.path())).collect(Collectors.toSet());
            if ("deny".equals(CLASSIFICATION.get(segment))) {
                assertThat(listed).as("denied service %s has no entries", segment).doesNotContain(segment);
            }
        }
        assertThat(ROUTES).extracting(r -> segmentOf(r.path()))
                .allSatisfy(segment -> assertThat(CLASSIFICATION).containsEntry(segment, "partial"));
    }

    @Test
    void every_listed_route_is_allowed_with_its_scope_and_denied_without_it() {
        for (AgentProperties.Route route : ROUTES) {
            String path = concrete(route.path());
            HttpMethod method = HttpMethod.valueOf(route.method());
            Long limit = route.maxBodyBytes();
            if (limit == null) {
                assertThat(allowed(method, path, route.scope())).as("%s %s", route.method(), path).isTrue();
            }
            String other = "agent.read".equals(route.scope()) ? "agent.draft" : "agent.read";
            assertThat(allowed(method, path, other)).as("without scope %s %s", route.method(), path).isFalse();
        }
    }

    @Test
    void every_route_class_declared_in_the_gateway_configuration_is_denied_unless_the_table_lists_it() {
        YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("application.yml"));
        Properties flat = yaml.getObject();
        Pattern key = Pattern.compile("gateway\\.routing\\.organization-route-classes\\.[a-z-]+\\[\\d+]\\.path");
        Set<String> declared = new TreeSet<>();
        flat.forEach((k, v) -> {
            if (key.matcher(k.toString()).matches()) {
                declared.add(v.toString());
            }
        });
        assertThat(declared).as("route classes were found in application.yml").hasSizeGreaterThan(20);

        Set<String> listedConcrete = ROUTES.stream().map(r -> r.method() + " " + concrete(r.path()))
                .collect(Collectors.toSet());
        List<String> leaks = new ArrayList<>();
        for (String template : declared) {
            String path = concrete(template);
            for (HttpMethod method : List.of(HttpMethod.GET, HttpMethod.POST, HttpMethod.PUT,
                    HttpMethod.PATCH, HttpMethod.DELETE)) {
                if (allowed(method, path, ALL_SCOPES) && !listedConcrete.contains(method + " " + path)) {
                    leaks.add(method + " " + path);
                }
            }
        }
        assertThat(leaks).as("routes known to the gateway that the agent can reach without being listed")
                .isEmpty();
    }
}
