package ar.edu.utn.frc.tup.p4.apigateway.integration;

import ar.edu.utn.frc.tup.p4.apigateway.support.AbstractGatewayTest;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

/** Verifies the anonymous attendance claim limit using the production route entry with a small budget. */
@TestPropertySource(properties = {
        "gateway.rate-limit.trusted-proxies[0]=127.0.0.1/32",
        // A small budget keeps the test fast; the production default is pinned by AttendanceScanRateLimitPropertiesTest.
        // Slow refill keeps exhaustion deterministic on slower CI machines.
        "RATE_LIMIT_ATTENDANCE_SCAN_CAPACITY=20",
        "RATE_LIMIT_ATTENDANCE_SCAN_REFILL=1"
})
class AttendanceScanRateLimitIT extends AbstractGatewayTest {

    private static final String CLAIMS = "/api/course/public/attendance/claims";
    private static final int CAPACITY = 20;

    @Test
    void the_claim_is_rejected_after_the_per_ip_budget() {
        for (int i = 0; i < CAPACITY; i++) {
            client.post().uri(CLAIMS).header("X-Real-IP", "203.0.113.140")
                    .exchange().expectStatus().isOk();
        }
        client.post().uri(CLAIMS).header("X-Real-IP", "203.0.113.140")
                .exchange().expectStatus().isEqualTo(429)
                .expectHeader().value("Retry-After", value ->
                        assertThat(Long.parseLong(value)).isPositive());

        // A different client behind the same proxy retains its entire budget.
        client.post().uri(CLAIMS).header("X-Real-IP", "203.0.113.141")
                .exchange().expectStatus().isOk();
    }

    @Test
    void a_trailing_slash_does_not_escape_the_per_ip_budget() {
        for (int i = 0; i < CAPACITY; i++) {
            client.post().uri(CLAIMS + "/").header("X-Real-IP", "203.0.113.143")
                    .exchange().expectStatus().isOk();
        }
        client.post().uri(CLAIMS).header("X-Real-IP", "203.0.113.143")
                .exchange().expectStatus().isEqualTo(429);
    }

    @Test
    void other_public_attendance_endpoints_do_not_consume_the_claim_budget() {
        for (int i = 0; i < 5; i++) {
            client.get().uri("/api/course/public/attendance/status")
                    .header("X-Real-IP", "203.0.113.142")
                    .exchange().expectStatus().isOk();
        }
        for (int i = 0; i < CAPACITY; i++) {
            client.post().uri(CLAIMS).header("X-Real-IP", "203.0.113.142")
                    .exchange().expectStatus().isOk();
        }
    }
}
