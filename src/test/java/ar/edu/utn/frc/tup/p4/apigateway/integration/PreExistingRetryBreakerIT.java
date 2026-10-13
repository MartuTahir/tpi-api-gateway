package ar.edu.utn.frc.tup.p4.apigateway.integration;

import ar.edu.utn.frc.tup.p4.apigateway.support.AbstractGatewayTest;
import ar.edu.utn.frc.tup.p4.apigateway.web.GatewayErrorHandler;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Pins a behaviour that exists today, with the variant flag off: on the stable lane a 500 is converted
 * by the breaker fallback, which commits the response, so the default Retry filter never re-issues the
 * call. When this is fixed in its own change, this test must be flipped on purpose.
 */
class PreExistingRetryBreakerIT extends AbstractGatewayTest {

    @Autowired
    CircuitBreakerRegistry circuitBreakerRegistry;

    private ListAppender<ILoggingEvent> errors;

    @BeforeEach
    void captureErrors() {
        errors = new ListAppender<>();
        errors.start();
        ((Logger) LoggerFactory.getLogger(GatewayErrorHandler.class)).addAppender(errors);
    }

    @AfterEach
    void restore() {
        ((Logger) LoggerFactory.getLogger(GatewayErrorHandler.class)).detachAppender(errors);
        circuitBreakerRegistry.getAllCircuitBreakers().forEach(CircuitBreaker::reset);
        DESTINATION.setDispatcher(okDispatcher());
    }

    private static Dispatcher okDispatcher() {
        return new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                return new MockResponse().setResponseCode(200).setBody("ok");
            }
        };
    }

    @Test
    void a_500_converted_by_the_stable_breaker_fallback_is_not_retried() {
        AtomicInteger calls = new AtomicInteger();
        DESTINATION.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                return calls.getAndIncrement() == 0
                        ? new MockResponse().setResponseCode(500)
                        : new MockResponse().setResponseCode(200).setBody("ok");
            }
        });

        client.get().uri("/api/users/public/ping").exchange().expectStatus().isEqualTo(503);

        assertThat(calls.get())
                .as("pre-existing: the fallback commits the response and the Retry never re-issues the call")
                .isEqualTo(1);
        assertThat(errors.list)
                .as("the Retry must not try to reset a response the fallback already committed")
                .noneMatch(e -> e.getLevel() == Level.ERROR);
    }
}
