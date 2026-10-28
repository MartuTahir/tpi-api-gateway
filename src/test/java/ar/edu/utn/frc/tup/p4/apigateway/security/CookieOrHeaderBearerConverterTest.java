package ar.edu.utn.frc.tup.p4.apigateway.security;

import ar.edu.utn.frc.tup.p4.apigateway.routing.PublicRouteMatcher;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpCookie;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthenticationToken;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * Platform and organization sessions travel in separate access cookies. The
 * request header decides which one authenticates, so a browser that holds both
 * never presents one namespace's token to the other.
 */
class CookieOrHeaderBearerConverterTest {

    private final PublicRouteMatcher publicRoutes = mock(PublicRouteMatcher.class);
    private final CookieOrHeaderBearerConverter converter = new CookieOrHeaderBearerConverter(publicRoutes);

    private String tokenFor(MockServerHttpRequest.BaseBuilder<?> request) {
        var auth = converter.convert(MockServerWebExchange.from(request)).block();
        return auth == null ? null : ((BearerTokenAuthenticationToken) auth).getToken();
    }

    @Test
    void the_platform_cookie_is_accepted_on_platform_requests() {
        String token = tokenFor(MockServerHttpRequest.get("/api/users/platform/organizations")
                .header(CookieOrHeaderBearerConverter.NAMESPACE_HEADER, "platform")
                .cookie(new HttpCookie("fu_at", "org-token"), new HttpCookie("fu_pat", "platform-token")));

        assertThat(token).isEqualTo("platform-token");
    }

    @Test
    void requests_without_the_namespace_header_keep_using_the_organization_cookie() {
        String token = tokenFor(MockServerHttpRequest.get("/api/users/me")
                .cookie(new HttpCookie("fu_at", "org-token"), new HttpCookie("fu_pat", "platform-token")));

        assertThat(token).isEqualTo("org-token");
    }

    @Test
    void a_platform_request_never_falls_back_to_the_organization_cookie() {
        String token = tokenFor(MockServerHttpRequest.get("/api/users/platform/organizations")
                .header(CookieOrHeaderBearerConverter.NAMESPACE_HEADER, "platform")
                .cookie(new HttpCookie("fu_at", "org-token")));

        assertThat(token).isNull();
    }

    @Test
    void an_unknown_namespace_value_selects_the_organization_cookie() {
        String token = tokenFor(MockServerHttpRequest.get("/api/users/me")
                .header(CookieOrHeaderBearerConverter.NAMESPACE_HEADER, "other")
                .cookie(new HttpCookie("fu_at", "org-token"), new HttpCookie("fu_pat", "platform-token")));

        assertThat(token).isEqualTo("org-token");
    }

    @Test
    void the_authorization_header_still_wins_over_both_cookies() {
        String token = tokenFor(MockServerHttpRequest.get("/api/users/me")
                .header("Authorization", "Bearer header-token")
                .header(CookieOrHeaderBearerConverter.NAMESPACE_HEADER, "platform")
                .cookie(new HttpCookie("fu_pat", "platform-token")));

        assertThat(token).isEqualTo("header-token");
    }
}
