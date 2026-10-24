package ar.edu.utn.frc.tup.p4.apigateway.routing;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpMethod;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;

import static org.assertj.core.api.Assertions.assertThat;

class TeacherGitRouteMatcherTest {

    private static final String UUID = "11111111-1111-4111-8111-111111111111";
    private static final String REPO = "/api/practical-challenge/challenges/" + UUID
            + "/git-local/repository.git";
    private static final String AUTHORIZATIONS = "/api/practical-challenge/challenges/" + UUID
            + "/git-local/authorizations";

    @ParameterizedTest(name = "{0} {1}?{2} -> {3}")
    @CsvSource({
            "POST, /api/practical-challenge/git-local/bootstrap/exchange, , EXCHANGE",
            "POST, /api/practical-challenge/git-local/bootstrap/exchange/, , NONE",
            "POST, /api/practical-challenge/git-local/bootstrap/exchange/extra, , NONE",
            "POST, /api/practical-challenge/git-local/bootstrap/exchange, x=1, NONE",
            "GET, /api/practical-challenge/git-local/bootstrap/exchange, , NONE",
            "GET, /api/practical-challenge/challenges/11111111-1111-4111-8111-111111111111/git-local/repository.git/info/refs, service=git-upload-pack, GIT",
            "GET, /api/practical-challenge/challenges/11111111-1111-4111-8111-111111111111/git-local/repository.git/info/refs, service=git-receive-pack, GIT",
            "GET, /api/practical-challenge/challenges/11111111-1111-4111-8111-111111111111/git-local/repository.git/info/refs, , NONE",
            "GET, /api/practical-challenge/challenges/11111111-1111-4111-8111-111111111111/git-local/repository.git/info/refs, service=git-archive, NONE",
            "GET, /api/practical-challenge/challenges/11111111-1111-4111-8111-111111111111/git-local/repository.git/info/refs, service=git-upload-pack&x=1, NONE",
            "GET, /api/practical-challenge/challenges/11111111-1111-4111-8111-111111111111/git-local/repository.git/info/refs, service=git-upload-pack&service=git-receive-pack, NONE",
            "GET, /api/practical-challenge/challenges/11111111-1111-4111-8111-111111111111/git-local/repository.git/info/refs, SERVICE=git-upload-pack, NONE",
            "GET, /api/practical-challenge/challenges/11111111-1111-4111-8111-111111111111/git-local/repository.git/info/refs, service=git-upload-pack%00, NONE",
            "GET, /api/practical-challenge/challenges/11111111-1111-4111-8111-111111111111/git-local/repository.git/info/refs, service=git+upload-pack, NONE",
            "GET, /api/practical-challenge/challenges/11111111-1111-4111-8111-111111111111/git-local/repository.git/info/refs/, service=git-upload-pack, NONE",
            "POST, /api/practical-challenge/challenges/11111111-1111-4111-8111-111111111111/git-local/repository.git/git-upload-pack, , GIT",
            "POST, /api/practical-challenge/challenges/11111111-1111-4111-8111-111111111111/git-local/repository.git/git-receive-pack, , GIT",
            "POST, /api/practical-challenge/challenges/11111111-1111-4111-8111-111111111111/git-local/repository.git/git-receive-pack, service=git-receive-pack, NONE",
            "POST, /api/practical-challenge/challenges/11111111-1111-4111-8111-111111111111/git-local/repository.git/git-receive-pack/extra, , NONE",
            "POST, /api/practical-challenge/challenges/11111111-1111-4111-8111-111111111111/git-local/repository.git/git-receive-pack;x=1, , NONE",
            "GET, /api/practical-challenge/challenges/11111111-1111-4111-8111-111111111111/git-local/repository.git/git-receive-pack, , NONE",
            "POST, /api/practical-challenge/challenges/11111111-1111-4111-8111-111111111111/git-local/repository.git/info/refs, service=git-receive-pack, NONE",
            "GET, /api/practical-challenge/challenges/11111111-1111-4111-8111-11111111111A/git-local/repository.git/info/refs, service=git-upload-pack, NONE",
            "GET, /api/practical-challenge/challenges/not-a-uuid/git-local/repository.git/info/refs, service=git-upload-pack, NONE",
            "GET, /api/practical-challenge/challenges/11111111-1111-4111-8111-111111111111/git-local/repository%2egit/info/refs, service=git-upload-pack, NONE",
            "GET, /api/practical-challenge/challenges//11111111-1111-4111-8111-111111111111/git-local/repository.git/info/refs, service=git-upload-pack, NONE",
            "GET, /api/practical-challenge/challenges/11111111-1111-4111-8111-111111111111/git-local/repository.git/../repository.git/info/refs, service=git-upload-pack, NONE",
            "GET, /api/practical-challenge/challenges/11111111-1111-4111-8111-111111111111/git-local/authorizations, , MANAGEMENT",
            "POST, /api/practical-challenge/challenges/11111111-1111-4111-8111-111111111111/git-local/authorizations, , MANAGEMENT",
            "DELETE, /api/practical-challenge/challenges/11111111-1111-4111-8111-111111111111/git-local/authorizations/22222222-2222-4222-8222-222222222222, , MANAGEMENT",
            "DELETE, /api/practical-challenge/challenges/11111111-1111-4111-8111-111111111111/git-local/authorizations/22222222-2222-4222-8222-222222222222, x=1, NONE",
            "DELETE, /api/practical-challenge/challenges/11111111-1111-4111-8111-111111111111/git-local/authorizations/not-a-uuid, , NONE",
            "PUT, /api/practical-challenge/challenges/11111111-1111-4111-8111-111111111111/git-local/authorizations, , NONE",
            "GET, /api/practical-challenge/challenges/11111111-1111-4111-8111-111111111111/git-local/authorizations?x=1, , NONE"
    })
    void classifies_only_exact_combinations(String method, String path, String query, String expected) {
        String rawQuery = " ".equals(query) || (query == null || query.isBlank()) ? null : query.trim();
        assertThat(TeacherGitRouteMatcher.classify(HttpMethod.valueOf(method.trim()), path.trim(), rawQuery))
                .isEqualTo(TeacherGitRouteMatcher.Endpoint.valueOf(expected.trim()));
    }

    @Test
    void public_desktop_excludes_management_and_ordinary_routes() {
        assertThat(TeacherGitRouteMatcher.isPublicDesktop(exchange(HttpMethod.POST,
                "/api/practical-challenge/git-local/bootstrap/exchange", null))).isTrue();
        assertThat(TeacherGitRouteMatcher.isPublicDesktop(exchange(HttpMethod.GET,
                REPO + "/info/refs", "service=git-upload-pack"))).isTrue();
        assertThat(TeacherGitRouteMatcher.isPublicDesktop(exchange(HttpMethod.GET, AUTHORIZATIONS, null))).isFalse();
        assertThat(TeacherGitRouteMatcher.isPublicDesktop(exchange(HttpMethod.GET,
                "/api/practical-challenge/challenges", null))).isFalse();
    }

    @Test
    void the_exchange_aware_public_overload_keeps_the_path_only_contract() {
        PublicRouteMatcher matcher = new PublicRouteMatcher();
        assertThat(matcher.isPublic(REPO + "/info/refs")).isFalse();
        assertThat(matcher.isPublic(exchange(HttpMethod.GET, REPO + "/info/refs",
                "service=git-upload-pack"))).isTrue();
        assertThat(matcher.isPublic(exchange(HttpMethod.GET, AUTHORIZATIONS, null))).isFalse();
    }

    private MockServerWebExchange exchange(HttpMethod method, String path, String query) {
        String uri = query == null ? path : path + "?" + query;
        return MockServerWebExchange.from(MockServerHttpRequest.method(method, uri).build());
    }
}
