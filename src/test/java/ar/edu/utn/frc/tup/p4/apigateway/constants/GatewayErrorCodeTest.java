package ar.edu.utn.frc.tup.p4.apigateway.constants;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

class GatewayErrorCodeTest {

    /** Wire value pattern: upper-case words joined by single underscores. */
    private static final Pattern SCREAMING_SNAKE_CASE = Pattern.compile("^[A-Z][A-Z0-9]*(_[A-Z0-9]+)*$");

    @Test
    void every_code_has_a_type_and_an_error_status() {
        assertThat(GatewayErrorCode.values()).allSatisfy(code -> {
            assertThat(code.type()).as("%s type", code).isNotNull();
            assertThat(code.status()).as("%s status", code).isNotNull();
            assertThat(code.status().isError()).as("%s status is an error", code).isTrue();
        });
    }

    @Test
    void names_are_unique_and_screaming_snake_case() {
        List<String> names = Arrays.stream(GatewayErrorCode.values()).map(Enum::name).toList();

        assertThat(names).doesNotHaveDuplicates()
                .allSatisfy(name -> assertThat(SCREAMING_SNAKE_CASE.matcher(name).matches())
                        .as("code %s is not SCREAMING_SNAKE_CASE", name).isTrue());
    }

    @Test
    void every_error_type_maps_to_a_code_with_that_same_type() throws Exception {
        for (URI type : errorTypes()) {
            // A known type decides the code; unexpected-error splits on a 5xx here.
            GatewayErrorCode code = GatewayErrorCode.fromType(type, HttpStatus.INTERNAL_SERVER_ERROR);
            assertThat(code.type()).as("code for %s", type).isEqualTo(type);
        }
    }

    @Test
    void each_type_maps_to_its_approved_code() {
        assertThat(GatewayErrorCode.fromType(ErrorTypes.NOT_AUTHENTICATED, HttpStatus.UNAUTHORIZED))
                .isEqualTo(GatewayErrorCode.UNAUTHENTICATED);
        assertThat(GatewayErrorCode.fromType(ErrorTypes.ACCESS_DENIED, HttpStatus.FORBIDDEN))
                .isEqualTo(GatewayErrorCode.FORBIDDEN);
        assertThat(GatewayErrorCode.fromType(ErrorTypes.ROUTE_NOT_FOUND, HttpStatus.NOT_FOUND))
                .isEqualTo(GatewayErrorCode.ROUTE_NOT_FOUND);
        assertThat(GatewayErrorCode.fromType(ErrorTypes.METHOD_NOT_ALLOWED, HttpStatus.METHOD_NOT_ALLOWED))
                .isEqualTo(GatewayErrorCode.METHOD_NOT_ALLOWED);
        assertThat(GatewayErrorCode.fromType(ErrorTypes.SERVICE_UNAVAILABLE, HttpStatus.SERVICE_UNAVAILABLE))
                .isEqualTo(GatewayErrorCode.SERVICE_UNAVAILABLE);
        assertThat(GatewayErrorCode.fromType(ErrorTypes.SESSION_CLOSED, HttpStatus.UNAUTHORIZED))
                .isEqualTo(GatewayErrorCode.USERS_SESSION_CLOSED);
        assertThat(GatewayErrorCode.fromType(ErrorTypes.PENDING_ACCOUNT, HttpStatus.FORBIDDEN))
                .isEqualTo(GatewayErrorCode.USERS_PENDING_ACCOUNT);
        assertThat(GatewayErrorCode.fromType(ErrorTypes.PASSWORD_CHANGE_REQUIRED, HttpStatus.FORBIDDEN))
                .isEqualTo(GatewayErrorCode.USERS_PASSWORD_CHANGE_REQUIRED);
        assertThat(GatewayErrorCode.fromType(ErrorTypes.ONBOARDING_PENDING, HttpStatus.FORBIDDEN))
                .isEqualTo(GatewayErrorCode.USERS_ONBOARDING_PENDING);
        assertThat(GatewayErrorCode.fromType(ErrorTypes.TOO_MANY_ATTEMPTS, HttpStatus.TOO_MANY_REQUESTS))
                .isEqualTo(GatewayErrorCode.GATEWAY_RATE_LIMITED);
        assertThat(GatewayErrorCode.fromType(ErrorTypes.SERVICE_OVERLOADED, HttpStatus.SERVICE_UNAVAILABLE))
                .isEqualTo(GatewayErrorCode.GATEWAY_SERVICE_OVERLOADED);
        assertThat(GatewayErrorCode.fromType(ErrorTypes.GATEWAY_UPSTREAM_UNAVAILABLE, HttpStatus.SERVICE_UNAVAILABLE))
                .isEqualTo(GatewayErrorCode.GATEWAY_UPSTREAM_UNAVAILABLE);
        assertThat(GatewayErrorCode.fromType(ErrorTypes.ASSESSMENT_REVOKED, HttpStatus.UNAUTHORIZED))
                .isEqualTo(GatewayErrorCode.GATEWAY_ASSESSMENT_REVOKED);
        assertThat(GatewayErrorCode.fromType(ErrorTypes.INVALID_AUDIENCE, HttpStatus.FORBIDDEN))
                .isEqualTo(GatewayErrorCode.GATEWAY_INVALID_AUDIENCE);
        assertThat(GatewayErrorCode.fromType(ErrorTypes.ORGANIZATION_MISMATCH, HttpStatus.FORBIDDEN))
                .isEqualTo(GatewayErrorCode.GATEWAY_ORGANIZATION_MISMATCH);
        assertThat(GatewayErrorCode.fromType(ErrorTypes.ORGANIZATION_REQUIRED, HttpStatus.FORBIDDEN))
                .isEqualTo(GatewayErrorCode.GATEWAY_ORGANIZATION_REQUIRED);
    }

    @Test
    void gateway_codes_have_the_approved_default_status() {
        assertThat(GatewayErrorCode.GATEWAY_RATE_LIMITED.status()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(GatewayErrorCode.GATEWAY_SERVICE_OVERLOADED.status()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(GatewayErrorCode.GATEWAY_UPSTREAM_UNAVAILABLE.status()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(GatewayErrorCode.GATEWAY_ASSESSMENT_REVOKED.status()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(GatewayErrorCode.GATEWAY_INVALID_AUDIENCE.status()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(GatewayErrorCode.GATEWAY_ORGANIZATION_MISMATCH.status()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(GatewayErrorCode.GATEWAY_ORGANIZATION_MISMATCH.type())
                .isEqualTo(ErrorTypes.ORGANIZATION_MISMATCH);
        assertThat(GatewayErrorCode.GATEWAY_ORGANIZATION_REQUIRED.status()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(GatewayErrorCode.GATEWAY_ORGANIZATION_REQUIRED.type())
                .isEqualTo(ErrorTypes.ORGANIZATION_REQUIRED);
        assertThat(GatewayErrorCode.GATEWAY_REQUEST_REJECTED.status()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(GatewayErrorCode.GATEWAY_REQUEST_REJECTED.type()).isEqualTo(ErrorTypes.UNEXPECTED_ERROR);
    }

    @Test
    void unexpected_error_splits_on_the_status() {
        assertThat(GatewayErrorCode.fromType(ErrorTypes.UNEXPECTED_ERROR, HttpStatus.INTERNAL_SERVER_ERROR))
                .isEqualTo(GatewayErrorCode.INTERNAL_ERROR);
        assertThat(GatewayErrorCode.fromType(ErrorTypes.UNEXPECTED_ERROR, HttpStatus.BAD_GATEWAY))
                .isEqualTo(GatewayErrorCode.INTERNAL_ERROR);
        assertThat(GatewayErrorCode.fromType(ErrorTypes.UNEXPECTED_ERROR, HttpStatus.BAD_REQUEST))
                .isEqualTo(GatewayErrorCode.GATEWAY_REQUEST_REJECTED);
        assertThat(GatewayErrorCode.fromType(ErrorTypes.UNEXPECTED_ERROR, HttpStatus.CONFLICT))
                .isEqualTo(GatewayErrorCode.GATEWAY_REQUEST_REJECTED);
    }

    @Test
    void from_status_maps_the_shared_statuses_and_splits_the_rest() {
        assertThat(GatewayErrorCode.fromStatus(HttpStatus.UNAUTHORIZED)).isEqualTo(GatewayErrorCode.UNAUTHENTICATED);
        assertThat(GatewayErrorCode.fromStatus(HttpStatus.FORBIDDEN)).isEqualTo(GatewayErrorCode.FORBIDDEN);
        assertThat(GatewayErrorCode.fromStatus(HttpStatus.NOT_FOUND)).isEqualTo(GatewayErrorCode.ROUTE_NOT_FOUND);
        assertThat(GatewayErrorCode.fromStatus(HttpStatus.METHOD_NOT_ALLOWED))
                .isEqualTo(GatewayErrorCode.METHOD_NOT_ALLOWED);
        assertThat(GatewayErrorCode.fromStatus(HttpStatus.SERVICE_UNAVAILABLE))
                .isEqualTo(GatewayErrorCode.SERVICE_UNAVAILABLE);
        assertThat(GatewayErrorCode.fromStatus(HttpStatus.INTERNAL_SERVER_ERROR))
                .isEqualTo(GatewayErrorCode.INTERNAL_ERROR);
        assertThat(GatewayErrorCode.fromStatus(HttpStatus.GATEWAY_TIMEOUT)).isEqualTo(GatewayErrorCode.INTERNAL_ERROR);
        assertThat(GatewayErrorCode.fromStatus(HttpStatusCode.valueOf(520))).isEqualTo(GatewayErrorCode.INTERNAL_ERROR);
        assertThat(GatewayErrorCode.fromStatus(HttpStatus.BAD_REQUEST))
                .isEqualTo(GatewayErrorCode.GATEWAY_REQUEST_REJECTED);
        assertThat(GatewayErrorCode.fromStatus(HttpStatusCode.valueOf(499)))
                .isEqualTo(GatewayErrorCode.GATEWAY_REQUEST_REJECTED);
    }

    @Test
    void a_status_that_is_not_an_error_is_an_internal_error() {
        assertThat(GatewayErrorCode.fromStatus(HttpStatus.CONTINUE)).isEqualTo(GatewayErrorCode.INTERNAL_ERROR);
        assertThat(GatewayErrorCode.fromStatus(HttpStatus.OK)).isEqualTo(GatewayErrorCode.INTERNAL_ERROR);
        assertThat(GatewayErrorCode.fromStatus(HttpStatus.FOUND)).isEqualTo(GatewayErrorCode.INTERNAL_ERROR);
    }

    @Test
    void the_unexpected_error_type_uses_the_shared_code_of_a_mapped_status() {
        assertThat(GatewayErrorCode.fromType(ErrorTypes.UNEXPECTED_ERROR, HttpStatus.UNAUTHORIZED))
                .isEqualTo(GatewayErrorCode.UNAUTHENTICATED);
        assertThat(GatewayErrorCode.fromType(ErrorTypes.UNEXPECTED_ERROR, HttpStatus.SERVICE_UNAVAILABLE))
                .isEqualTo(GatewayErrorCode.SERVICE_UNAVAILABLE);
    }

    @Test
    void an_unknown_type_splits_on_the_status() {
        URI unknown = URI.create("https://tpi.utn.frc/errors/organization-unavailable");

        // A type this enum does not know yet (a future one on another branch)
        // falls back to the shared code of its status.
        assertThat(GatewayErrorCode.fromType(unknown, HttpStatus.SERVICE_UNAVAILABLE))
                .isEqualTo(GatewayErrorCode.SERVICE_UNAVAILABLE);
        assertThat(GatewayErrorCode.fromType(unknown, HttpStatus.FORBIDDEN))
                .isEqualTo(GatewayErrorCode.FORBIDDEN);
        assertThat(GatewayErrorCode.fromType(unknown, HttpStatus.BAD_GATEWAY))
                .isEqualTo(GatewayErrorCode.INTERNAL_ERROR);
        assertThat(GatewayErrorCode.fromType(unknown, HttpStatus.UNPROCESSABLE_ENTITY))
                .isEqualTo(GatewayErrorCode.GATEWAY_REQUEST_REJECTED);
    }

    private static List<URI> errorTypes() throws IllegalAccessException {
        List<URI> types = new ArrayList<>();
        for (Field field : ErrorTypes.class.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers()) && Modifier.isPublic(field.getModifiers())
                    && field.getType() == URI.class) {
                types.add((URI) field.get(null));
            }
        }
        assertThat(types).as("public ErrorTypes constants").isNotEmpty();
        return types;
    }

    @Test
    void agent_revoked_is_a_401_with_its_own_type_and_resolves_back_from_it() {
        assertThat(GatewayErrorCode.GATEWAY_AGENT_REVOKED.status()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(ErrorTypes.AGENT_REVOKED.toString()).isEqualTo("https://tpi.utn.frc/errors/agent-revoked");
        assertThat(GatewayErrorCode.fromType(ErrorTypes.AGENT_REVOKED, HttpStatus.UNAUTHORIZED))
                .isEqualTo(GatewayErrorCode.GATEWAY_AGENT_REVOKED);
        assertThat(GatewayErrorCode.GATEWAY_AGENT_TOKEN_EXPIRED.status()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(ErrorTypes.AGENT_TOKEN_EXPIRED.toString())
                .isEqualTo("https://tpi.utn.frc/errors/agent-token-expired");
        assertThat(GatewayErrorCode.fromType(ErrorTypes.AGENT_TOKEN_EXPIRED, HttpStatus.UNAUTHORIZED))
                .isEqualTo(GatewayErrorCode.GATEWAY_AGENT_TOKEN_EXPIRED);
    }
}
