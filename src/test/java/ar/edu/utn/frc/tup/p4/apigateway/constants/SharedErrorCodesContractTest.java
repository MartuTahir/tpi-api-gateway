package ar.edu.utn.frc.tup.p4.apigateway.constants;

import ar.edu.utn.frc.tup.p4.apigateway.web.ProblemWriter;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Pins the codes the gateway shares with users-service (UsersErrorCode): same
 * name and same status, and the same type where both services agree. The
 * frontend has ONE handling branch per code, whoever answered.
 *
 * <p>The users-side values are copied here on purpose: the two repos share no
 * module, so this list is the contract both sides must keep. It mirrors the
 * "Codes shared with the gateway" table of the tpi-users catalog, which
 * tpi-users checks against {@code UsersErrorCode} on every build; a change on
 * either side must be copied to the other by hand until a CI check exists
 * (https://github.com/2026-P4-BE/tpi-api-gateway/issues/66).
 */
class SharedErrorCodesContractTest {

    private static final String BASE = "https://tpi.utn.frc/errors/";

    /** Shared code -> status users-service answers it with. */
    private static final Map<String, Integer> USERS_STATUS = Map.of(
            "UNAUTHENTICATED", 401,
            "FORBIDDEN", 403,
            "ROUTE_NOT_FOUND", 404,
            "METHOD_NOT_ALLOWED", 405,
            "SERVICE_UNAVAILABLE", 503,
            "INTERNAL_ERROR", 500,
            "USERS_SESSION_CLOSED", 401,
            "USERS_PENDING_ACCOUNT", 403,
            "USERS_PASSWORD_CHANGE_REQUIRED", 403,
            "USERS_ONBOARDING_PENDING", 403);

    /** Shared code -> type users-service answers it with, where both agree. */
    private static final Map<String, URI> USERS_TYPE = Map.of(
            "UNAUTHENTICATED", URI.create(BASE + "not-authenticated"),
            "FORBIDDEN", URI.create(BASE + "access-denied"),
            "ROUTE_NOT_FOUND", URI.create(BASE + "route-not-found"),
            "USERS_SESSION_CLOSED", URI.create(BASE + "session-closed"),
            "USERS_PENDING_ACCOUNT", URI.create(BASE + "pending-account"),
            "USERS_PASSWORD_CHANGE_REQUIRED", URI.create(BASE + "password-change-required"),
            "USERS_ONBOARDING_PENDING", URI.create(BASE + "onboarding-pending"));

    @Test
    void every_shared_code_exists_with_the_users_status() {
        assertThat(USERS_STATUS).hasSize(10);
        USERS_STATUS.forEach((name, status) -> {
            GatewayErrorCode code = GatewayErrorCode.valueOf(name);
            assertThat(code.status().value()).as("%s status", name).isEqualTo(status);
        });
    }

    @Test
    void the_shared_codes_with_one_type_on_both_sides_keep_it() {
        USERS_TYPE.forEach((name, type) ->
                assertThat(GatewayErrorCode.valueOf(name).type()).as("%s type", name).isEqualTo(type));
    }

    @Test
    void params_keys_are_camelCase_and_the_same_ones_users_sends() {
        // users-service ApiException#with(key, value) writes a snake_case root
        // extra and mirrors it into params via toCamelCase(key): pendingAccount
        // sends params.accountStatus, the 429/503 answers params.retryAfterSeconds.
        // The gateway must use the SAME params keys for the shared codes.
        Set<String> usersParamKeys = Set.of("accountStatus", "retryAfterSeconds");

        assertThat(ProblemWriter.PARAM_RETRY_AFTER_SECONDS).isEqualTo("retryAfterSeconds")
                .isIn(usersParamKeys);
    }

    @Test
    void the_known_type_divergences_are_the_documented_ones() {
        // Documented in docs/ERROR-CODES.md. The gateway `type` never changes
        // (other services key on it), so the shared `code` is what unifies
        // the two answers.
        //
        // METHOD_NOT_ALLOWED: users answers 405 with type route-not-found.
        assertThat(GatewayErrorCode.METHOD_NOT_ALLOWED.type())
                .isEqualTo(URI.create(BASE + "method-not-allowed"));
        // INTERNAL_ERROR: users answers 500 with type internal-error; the
        // gateway keeps unexpected-error.
        assertThat(GatewayErrorCode.INTERNAL_ERROR.type())
                .isEqualTo(URI.create(BASE + "unexpected-error"));
        // SERVICE_UNAVAILABLE: users answers service-unavailable by default and
        // storage-, course- or google-unavailable for a specific dependency, so
        // the type matches only in the default case; users documents that the code,
        // not the type, is the stable value; the gateway keeps
        // service-unavailable.
        assertThat(GatewayErrorCode.SERVICE_UNAVAILABLE.type())
                .isEqualTo(URI.create(BASE + "service-unavailable"));
    }
}
