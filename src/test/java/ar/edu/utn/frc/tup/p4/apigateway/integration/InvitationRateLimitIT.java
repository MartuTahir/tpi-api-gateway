package ar.edu.utn.frc.tup.p4.apigateway.integration;

import ar.edu.utn.frc.tup.p4.apigateway.support.AbstractGatewayTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.context.TestPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

/** Verifies invitation limits using the production route entries and capacities. */
@TestPropertySource(properties = {
        "gateway.rate-limit.trusted-proxies[0]=127.0.0.1/32",
        // Slow refill keeps exhaustion deterministic on slower CI machines.
        "RATE_LIMIT_INVITATIONS_STRICT_REFILL=1",
        "RATE_LIMIT_INVITATIONS_RELAXED_REFILL=1"
})
class InvitationRateLimitIT extends AbstractGatewayTest {

    @ParameterizedTest
    @CsvSource({
            "register, 10",
            "resend-otp, 10",
            "avatar-upload, 10",
            "verify-otp, 10",
            "peek, 30",
            "redeem, 30"
    })
    void each_endpoint_rejects_requests_after_its_own_budget(String endpoint, int capacity) {
        String path = "/api/users/public/invitations/" + endpoint;
        for (int i = 0; i < capacity; i++) {
            client.post().uri(path).header("X-Real-IP", "203.0.113.120")
                    .exchange().expectStatus().isOk();
        }
        client.post().uri(path).header("X-Real-IP", "203.0.113.120")
                .exchange().expectStatus().isEqualTo(429)
                .expectHeader().contentType("application/problem+json")
                .expectHeader().value("Retry-After", value ->
                        assertThat(Long.parseLong(value)).isPositive())
                .expectBody().jsonPath("$.type").value(type ->
                        assertThat((String) type).endsWith("/too-many-attempts"))
                .jsonPath("$.code").isEqualTo("GATEWAY_RATE_LIMITED")
                .jsonPath("$.params.retry_after_seconds").value(seconds ->
                        assertThat(((Number) seconds).longValue()).isPositive());

        // A different client behind the same proxy retains its entire budget.
        client.post().uri(path).header("X-Real-IP", "203.0.113.121")
                .exchange().expectStatus().isOk();
    }

    @ParameterizedTest
    @CsvSource({"register, 10", "verify-otp, 10", "resend-otp, 10", "peek, 30"})
    void staff_endpoints_reject_after_their_per_ip_budget(String endpoint, int capacity) {
        String path = "/api/users/public/staff-invitations/" + endpoint;
        for (int i = 0; i < capacity; i++) {
            client.post().uri(path).header("X-Real-IP", "203.0.113.130")
                    .exchange().expectStatus().isOk();
        }
        client.post().uri(path).header("X-Real-IP", "203.0.113.130")
                .exchange().expectStatus().isEqualTo(429).expectHeader().exists("Retry-After");
        client.post().uri(path).header("X-Real-IP", "203.0.113.131")
                .exchange().expectStatus().isOk();
    }

    @Test
    void exhausting_one_endpoint_does_not_consume_other_endpoint_buckets() {
        for (int i = 0; i < 10; i++) {
            client.post().uri("/api/users/public/invitations/register")
                    .header("X-Real-IP", "203.0.113.122")
                    .exchange().expectStatus().isOk();
        }
        client.post().uri("/api/users/public/invitations/register")
                .header("X-Real-IP", "203.0.113.122")
                .exchange().expectStatus().isEqualTo(429);

        for (String endpoint : new String[]{"verify-otp", "peek", "redeem"}) {
            client.post().uri("/api/users/public/invitations/" + endpoint)
                    .header("X-Real-IP", "203.0.113.122")
                    .exchange().expectStatus().isOk();
        }
    }

    @Test
    void a_trailing_slash_shares_the_endpoint_bucket() {
        for (int i = 0; i < 10; i++) {
            client.post().uri("/api/users/public/invitations/register")
                    .header("X-Real-IP", "203.0.113.123")
                    .exchange().expectStatus().isOk();
        }
        for (String variant : new String[]{"/api/users/public/invitations/register/"}) {
            client.post().uri(variant)
                    .header("X-Real-IP", "203.0.113.123")
                    .exchange().expectStatus().isEqualTo(429);
        }
    }
}
