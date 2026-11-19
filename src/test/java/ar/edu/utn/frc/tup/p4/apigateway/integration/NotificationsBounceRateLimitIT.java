package ar.edu.utn.frc.tup.p4.apigateway.integration;

import ar.edu.utn.frc.tup.p4.apigateway.support.AbstractGatewayTest;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/** Verifies the public Notifications bounce webhook is limited by client IP. */
@TestPropertySource(properties = {
        "gateway.rate-limit.trusted-proxies[0]=127.0.0.1/32",
        "RATE_LIMIT_MAIL_BOUNCE_CAPACITY=2",
        "RATE_LIMIT_MAIL_BOUNCE_REFILL=1"
})
class NotificationsBounceRateLimitIT extends AbstractGatewayTest {

    private static final String BOUNCE_PATH = "/api/notifications/mailing/bounces";

    @Test
    void the_public_webhook_is_rejected_after_its_per_ip_budget() throws InterruptedException {
        for (int attempt = 0; attempt < 2; attempt++) {
            client.post().uri(BOUNCE_PATH).header("X-Real-IP", "203.0.113.220")
                    .exchange().expectStatus().isOk();
            assertThat(lastRequestToDestination().getPath()).isEqualTo(BOUNCE_PATH);
        }

        client.post().uri(BOUNCE_PATH).header("X-Real-IP", "203.0.113.220")
                .exchange().expectStatus().isEqualTo(429)
                .expectHeader().value("Retry-After", value ->
                        assertThat(Long.parseLong(value)).isPositive());
        assertNoDestinationRequest();

        client.post().uri(BOUNCE_PATH).header("X-Real-IP", "203.0.113.221")
                .exchange().expectStatus().isOk();
        assertThat(lastRequestToDestination().getPath()).isEqualTo(BOUNCE_PATH);
    }

    private void assertNoDestinationRequest() throws InterruptedException {
        assertThat(DESTINATION.takeRequest(250, TimeUnit.MILLISECONDS)).isNull();
    }
}
