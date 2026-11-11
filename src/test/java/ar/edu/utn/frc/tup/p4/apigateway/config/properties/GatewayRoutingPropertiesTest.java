package ar.edu.utn.frc.tup.p4.apigateway.config.properties;

import ar.edu.utn.frc.tup.p4.apigateway.routing.OrganizationRouteClass;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.http.HttpMethod;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class GatewayRoutingPropertiesTest {

    @Test
    void configured_patterns_declare_each_organization_route_class() {
        GatewayRoutingProperties properties = new GatewayRoutingProperties(
                List.of("users-service"), "-service", "/api");

        assertThat(classify(properties, "/api/users/public/auth/token", HttpMethod.POST, true))
                .isEqualTo(OrganizationRouteClass.PUBLIC);
        assertThat(classify(properties, "/api/users/platform/organizations", HttpMethod.GET, false))
                .isEqualTo(OrganizationRouteClass.PLATFORM);
        assertThat(classify(properties, "/api/users/internal/authz/users/1/permissions", HttpMethod.GET, false))
                .isEqualTo(OrganizationRouteClass.SERVICE_ORGLESS);
        assertThat(classify(properties, "/api/users/actuator/health", HttpMethod.GET, false))
                .isEqualTo(OrganizationRouteClass.SERVICE_ORGLESS);
        assertThat(classify(properties, "/api/users/actuator/health/readiness", HttpMethod.GET, false))
                .isEqualTo(OrganizationRouteClass.SERVICE_ORGLESS);
        assertThat(classify(properties, "/api/users/actuator/prometheus", HttpMethod.GET, false))
                .isEqualTo(OrganizationRouteClass.SERVICE_ORGLESS);
        assertThat(classify(properties, "/api/practical-challenge/assessment/ingest", HttpMethod.POST, false))
                .isEqualTo(OrganizationRouteClass.SERVICE_ORGLESS);
        assertThat(classify(properties, "/api/users/profile/1", HttpMethod.GET, false))
                .isEqualTo(OrganizationRouteClass.SERVICE_TENANT);
        assertThat(classify(properties, "/actuator/health", HttpMethod.GET, false)).isNull();
    }

    @Test
    void public_and_exception_patterns_win_over_the_tenant_wildcard() {
        GatewayRoutingProperties properties = new GatewayRoutingProperties(
                List.of("users-service"), "-service", "/api");

        assertThat(classify(properties, "/api/users/public/auth/login", HttpMethod.POST, true))
                .isEqualTo(OrganizationRouteClass.PUBLIC);
        assertThat(classify(properties, "/api/users/internal/authz/users/1/permissions", HttpMethod.GET, false))
                .isEqualTo(OrganizationRouteClass.SERVICE_ORGLESS);
        assertThat(classify(properties, "/api/users/me", HttpMethod.GET, false))
                .isEqualTo(OrganizationRouteClass.PLATFORM);
    }

    @Test
    void global_parameter_reads_are_orgless_but_effective_reads_and_writes_are_tenant_scoped() {
        GatewayRoutingProperties properties = new GatewayRoutingProperties(
                List.of("backoffice-service"), "-service", "/api");

        assertThat(classify(properties, "/api/backoffice/parameters", HttpMethod.GET, false))
                .isEqualTo(OrganizationRouteClass.SERVICE_ORGLESS);
        assertThat(classify(properties, "/api/backoffice/parameters/definitions/credit", HttpMethod.GET, false))
                .isEqualTo(OrganizationRouteClass.SERVICE_ORGLESS);
        assertThat(classify(properties, "/api/backoffice/parameters/course-defaults/effective",
                HttpMethod.GET, false)).isEqualTo(OrganizationRouteClass.SERVICE_TENANT);
        assertThat(classify(properties, "/api/backoffice/parameters/course-defaults/final-exam",
                HttpMethod.GET, false)).isEqualTo(OrganizationRouteClass.SERVICE_ORGLESS);
        assertThat(classify(properties, "/api/backoffice/parameters/course-defaults/final-exam",
                HttpMethod.PUT, false)).isEqualTo(OrganizationRouteClass.SERVICE_TENANT);
    }

    @Test
    void platform_organization_summary_export_routes_are_platform_while_report_exports_stay_tenant() {
        GatewayRoutingProperties properties = new GatewayRoutingProperties(
                List.of("backoffice-service"), "-service", "/api");
        String base = "/api/backoffice/platform/organizations/33333333-3333-4333-8333-333333333333/summary-exports";

        assertThat(classify(properties, base, HttpMethod.POST, false))
                .isEqualTo(OrganizationRouteClass.PLATFORM);
        assertThat(classify(properties, base + "/job-1", HttpMethod.GET, false))
                .isEqualTo(OrganizationRouteClass.PLATFORM);
        assertThat(classify(properties, base + "/job-1/download", HttpMethod.GET, false))
                .isEqualTo(OrganizationRouteClass.PLATFORM);
        assertThat(classify(properties, base, HttpMethod.GET, false))
                .isEqualTo(OrganizationRouteClass.SERVICE_TENANT);
        assertThat(classify(properties, base + "/job-1", HttpMethod.DELETE, false))
                .isEqualTo(OrganizationRouteClass.SERVICE_TENANT);
        assertThat(classify(properties, "/api/backoffice/reports/exports", HttpMethod.POST, false))
                .isEqualTo(OrganizationRouteClass.SERVICE_TENANT);
        assertThat(classify(properties, "/api/backoffice/reports/exports/job-1/download", HttpMethod.GET, false))
                .isEqualTo(OrganizationRouteClass.SERVICE_TENANT);
    }

    @Test
    void sandbox_sql_capability_read_is_orgless_but_the_rest_of_the_sandbox_stays_tenant_scoped() {
        GatewayRoutingProperties properties = new GatewayRoutingProperties(
                List.of("sandbox-service"), "-service", "/api");

        assertThat(classify(properties, "/api/sandbox/sql/operations/capability", HttpMethod.GET, false))
                .isEqualTo(OrganizationRouteClass.SERVICE_ORGLESS);
        assertThat(classify(properties, "/api/sandbox/sql/operations/capability", HttpMethod.POST, false))
                .isEqualTo(OrganizationRouteClass.SERVICE_TENANT);
        assertThat(classify(properties, "/api/sandbox/sql/operations/capability/other", HttpMethod.GET, false))
                .isEqualTo(OrganizationRouteClass.SERVICE_TENANT);
        assertThat(classify(properties, "/api/sandbox/sql/operations/execute", HttpMethod.POST, false))
                .isEqualTo(OrganizationRouteClass.SERVICE_TENANT);
    }

    @Test
    void legal_terms_admin_api_is_platform_while_the_rest_of_the_users_admin_area_is_unchanged() {
        GatewayRoutingProperties properties = new GatewayRoutingProperties(
                List.of("users-service"), "-service", "/api");

        assertThat(classify(properties, "/api/users/admin/legal/terms-versions", HttpMethod.GET, false))
                .isEqualTo(OrganizationRouteClass.PLATFORM);
        assertThat(classify(properties, "/api/users/admin/legal/terms-versions", HttpMethod.POST, false))
                .isEqualTo(OrganizationRouteClass.PLATFORM);
        assertThat(classify(properties, "/api/users/admin/legal/settings", HttpMethod.GET, false))
                .isEqualTo(OrganizationRouteClass.PLATFORM);
        assertThat(classify(properties, "/api/users/admin/legal/settings", HttpMethod.PATCH, false))
                .isEqualTo(OrganizationRouteClass.PLATFORM);
        assertThat(classify(properties, "/api/users/public/legal/terms", HttpMethod.GET, false))
                .isEqualTo(OrganizationRouteClass.SERVICE_TENANT);
        assertThat(classify(properties, "/api/users/admin/other", HttpMethod.GET, false))
                .isEqualTo(OrganizationRouteClass.SERVICE_TENANT);
    }

    @Test
    void llm_internal_prefix_is_service_internal_while_the_admin_prefix_stays_platform() {
        GatewayRoutingProperties properties = new GatewayRoutingProperties(
                List.of("llm-service"), "-service", "/api");

        assertThat(classify(properties, "/api/llm/internal/credit-purchases", HttpMethod.POST, false))
                .isEqualTo(OrganizationRouteClass.SERVICE_INTERNAL);
        assertThat(classify(properties, "/api/llm/internal/credit-pools/1", HttpMethod.GET, false))
                .isEqualTo(OrganizationRouteClass.SERVICE_INTERNAL);
        assertThat(classify(properties, "/api/llm/admin/consumption", HttpMethod.GET, false))
                .isEqualTo(OrganizationRouteClass.PLATFORM);
        assertThat(classify(properties, "/api/llm/courses/1/rubrics", HttpMethod.GET, false))
                .isEqualTo(OrganizationRouteClass.SERVICE_TENANT);
    }

    @Test
    void llm_help_manuals_are_platform_while_the_help_chat_stays_tenant() {
        GatewayRoutingProperties properties = new GatewayRoutingProperties(
                List.of("llm-service"), "-service", "/api");

        assertThat(classify(properties, "/api/llm/v1/help/manuals", HttpMethod.GET, false))
                .isEqualTo(OrganizationRouteClass.PLATFORM);
        assertThat(classify(properties, "/api/llm/v1/help/manuals", HttpMethod.POST, false))
                .isEqualTo(OrganizationRouteClass.PLATFORM);
        assertThat(classify(properties, "/api/llm/v1/help/manuals/42", HttpMethod.DELETE, false))
                .isEqualTo(OrganizationRouteClass.PLATFORM);
        assertThat(classify(properties, "/api/llm/v1/help/manuals/42/file", HttpMethod.GET, false))
                .isEqualTo(OrganizationRouteClass.PLATFORM);
        assertThat(classify(properties, "/api/llm/v1/help/chat", HttpMethod.POST, false))
                .isEqualTo(OrganizationRouteClass.SERVICE_TENANT);
        assertThat(classify(properties, "/api/llm/v1/help/chat/conversations", HttpMethod.GET, false))
                .isEqualTo(OrganizationRouteClass.SERVICE_TENANT);
        assertThat(classify(properties, "/api/llm/v1/help/manuals-extra", HttpMethod.GET, false))
                .isEqualTo(OrganizationRouteClass.SERVICE_TENANT);
    }

    @Test
    void route_class_patterns_bind_inside_the_existing_routing_configuration() {
        GatewayRoutingProperties properties = new Binder(new MapConfigurationPropertySource(Map.ofEntries(
                Map.entry("gateway.routing.allowlist[0]", "users-service"),
                Map.entry("gateway.routing.service-id-suffix", "-service"),
                Map.entry("gateway.routing.path-prefix", "/api"),
                Map.entry("gateway.routing.organization-route-classes.service-internal[0].method", "*"),
                Map.entry("gateway.routing.organization-route-classes.service-internal[0].path",
                        "/api/llm/internal/**"),
                Map.entry("gateway.routing.organization-route-classes.service-orgless[0].method", "GET"),
                Map.entry("gateway.routing.organization-route-classes.service-orgless[0].path",
                        "/api/users/internal/authz/**"),
                Map.entry("gateway.routing.organization-route-classes.service-tenant[0].method", "*"),
                Map.entry("gateway.routing.organization-route-classes.service-tenant[0].path", "/api/*/**"),
                Map.entry("gateway.routing.organization-route-classes.platform[0].method", "*"),
                Map.entry("gateway.routing.organization-route-classes.platform[0].path",
                        "/api/users/platform/**"))))
                .bindOrCreate("gateway.routing", GatewayRoutingProperties.class);

        assertThat(classify(properties, "/api/llm/internal/credit-purchases", HttpMethod.POST, false))
                .isEqualTo(OrganizationRouteClass.SERVICE_INTERNAL);
        assertThat(classify(properties, "/api/users/internal/authz/users/1/permissions", HttpMethod.GET, false))
                .isEqualTo(OrganizationRouteClass.SERVICE_ORGLESS);
    }

    private static OrganizationRouteClass classify(GatewayRoutingProperties properties, String path,
                                                     HttpMethod method, boolean publicRoute) {
        return properties.organizationRouteClass(path, method, publicRoute);
    }
}
