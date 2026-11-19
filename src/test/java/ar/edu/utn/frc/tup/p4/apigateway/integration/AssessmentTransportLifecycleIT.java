package ar.edu.utn.frc.tup.p4.apigateway.integration;

import ar.edu.utn.frc.tup.p4.apigateway.constants.ErrorTypes;
import ar.edu.utn.frc.tup.p4.apigateway.config.properties.AssessmentTransportProperties;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import java.time.Duration;
import static org.mockito.Mockito.doReturn;
import ar.edu.utn.frc.tup.p4.apigateway.routing.AssessmentTransportRoutes;
import ar.edu.utn.frc.tup.p4.apigateway.support.AbstractGatewayTest;
import ar.edu.utn.frc.tup.p4.apigateway.support.TokenFactory;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.reactive.server.FluxExchangeResult;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.Disposable;
import reactor.core.publisher.Mono;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

@TestPropertySource(properties = {
        "gateway.assessment-transport.git-max-concurrent=1",
        "gateway.assessment-transport.git-response-idle-timeout=3s",
        "gateway.assessment-transport.sse-enabled=true",
        "gateway.assessment-transport.sse-path=/api/practical-challenge/assessment/ai/events/**",
        "gateway.assessment-transport.sse-max-concurrent=1",
        "gateway.assessment-transport.sse-response-idle-timeout=2s"
})
@Import(AssessmentTransportLifecycleIT.TransportProbeConfiguration.class)
class AssessmentTransportLifecycleIT extends AbstractGatewayTest {

    @MockitoSpyBean
    private AssessmentTransportProperties transportProperties;

    private static final String SERVICE_ID = "practical-challenge-service";
    private static final String GIT_PATH = "/api/practical-challenge/assessment/git/info/refs?service=git-upload-pack";
    private static final String SSE_PATH = "/api/practical-challenge/assessment/ai/events/session-1";
    private static final AtomicInteger UPSTREAM_REQUESTS = new AtomicInteger();
    private static final AtomicReference<CountDownLatch> TRANSPORT_TERMINAL = new AtomicReference<>();
    private static final AtomicReference<ExchangeHandler> RESPONSE_PLAN = new AtomicReference<>(
            AssessmentTransportLifecycleIT::sendOk);
    private static final ExecutorService UPSTREAM_EXECUTOR = Executors.newCachedThreadPool(task -> {
        Thread thread = new Thread(task, "assessment-transport-upstream");
        thread.setDaemon(true);
        return thread;
    });
    private static final ScheduledExecutorService HEARTBEAT_EXECUTOR = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "assessment-sse-heartbeats");
        thread.setDaemon(true);
        return thread;
    });
    private static final HttpServer UPSTREAM = startUpstream();

    @DynamicPropertySource
    public static void properties(DynamicPropertyRegistry registry) {
        AbstractGatewayTest.properties(registry);
        registry.add("spring.cloud.discovery.client.simple.instances.practical-challenge-service[0].uri",
                () -> "http://127.0.0.1:" + UPSTREAM.getAddress().getPort());
    }

    @BeforeEach
    void resetUpstream() {
        // Keep startup validation real; shorten only the lifecycle clock for fast stream tests.
        doReturn(Duration.ofSeconds(5)).when(transportProperties).gitMaxDuration();
        doReturn(Duration.ofSeconds(5)).when(transportProperties).sseMaxDuration();
        UPSTREAM_REQUESTS.set(0);
        RESPONSE_PLAN.set(AssessmentTransportLifecycleIT::sendOk);
        TRANSPORT_TERMINAL.set(null);
    }

    @AfterAll
    static void stopUpstream() {
        UPSTREAM.stop(0);
        UPSTREAM_EXECUTOR.shutdownNow();
        HEARTBEAT_EXECUTOR.shutdownNow();
    }

    @Test
    void git_permit_stays_held_after_headers_and_returns_when_stream_completes() throws Exception {
        CountDownLatch firstChunkWritten = new CountDownLatch(1);
        CountDownLatch finishBody = new CountDownLatch(1);
        RESPONSE_PLAN.set(exchange -> {
            if (UPSTREAM_REQUESTS.get() > 1) {
                sendOk(exchange);
                return;
            }
            streamGitBody(exchange, firstChunkWritten, finishBody);
        });

        StreamCapture capture = capture(startGitResponse());
        try {
            assertThat(firstChunkWritten.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(capture.firstBuffer.await(10, TimeUnit.SECONDS)).isTrue();
            assertGitRejectedAsOverloaded();
            assertThat(UPSTREAM_REQUESTS).hasValue(1);
        } finally {
            finishBody.countDown();
        }

        assertThat(capture.completed.await(10, TimeUnit.SECONDS)).isTrue();
        assertThat(capture.body()).isEqualTo("firstsecond");
        assertGitRequestSucceeds();
        assertThat(UPSTREAM_REQUESTS).hasValue(2);
    }

    @Test
    void git_permit_returns_when_the_client_cancels_the_stream() throws Exception {
        CountDownLatch firstChunkWritten = new CountDownLatch(1);
        CountDownLatch finishBody = new CountDownLatch(1);
        CountDownLatch lifecycleTerminated = new CountDownLatch(1);
        TRANSPORT_TERMINAL.set(lifecycleTerminated);
        RESPONSE_PLAN.set(exchange -> {
            if (UPSTREAM_REQUESTS.get() > 1) {
                sendOk(exchange);
                return;
            }
            streamGitBody(exchange, firstChunkWritten, finishBody);
        });

        StreamCapture capture = capture(startGitResponse());
        try {
            assertThat(firstChunkWritten.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(capture.firstBuffer.await(10, TimeUnit.SECONDS)).isTrue();
            capture.cancel();
            assertThat(lifecycleTerminated.await(10, TimeUnit.SECONDS)).isTrue();
            assertGitRequestSucceeds();
            assertThat(UPSTREAM_REQUESTS).hasValue(2);
        } finally {
            finishBody.countDown();
            TRANSPORT_TERMINAL.set(null);
        }
    }

    @Test
    void git_permit_returns_after_an_upstream_body_error() throws Exception {
        CountDownLatch firstChunkWritten = new CountDownLatch(1);
        CountDownLatch lifecycleTerminated = new CountDownLatch(1);
        CountDownLatch failBody = new CountDownLatch(1);
        TRANSPORT_TERMINAL.set(lifecycleTerminated);
        RESPONSE_PLAN.set(exchange -> {
            if (UPSTREAM_REQUESTS.get() > 1) {
                sendOk(exchange);
                return;
            }
            exchange.getResponseHeaders().set(HttpHeaders.CONTENT_TYPE, "application/octet-stream");
            exchange.sendResponseHeaders(200, 256);
            try (OutputStream body = exchange.getResponseBody()) {
                body.write("partial".getBytes(StandardCharsets.UTF_8));
                body.flush();
                firstChunkWritten.countDown();
                await(failBody);
            }
        });

        StreamCapture capture = capture(startGitResponse());
        try {
            assertThat(firstChunkWritten.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(capture.firstBuffer.await(10, TimeUnit.SECONDS)).isTrue();
            failBody.countDown();
            assertThat(lifecycleTerminated.await(10, TimeUnit.SECONDS)).isTrue();
            assertGitRequestSucceeds();
            assertThat(UPSTREAM_REQUESTS).hasValue(2);
        } finally {
            failBody.countDown();
            capture.cancel();
            TRANSPORT_TERMINAL.set(null);
        }
    }

    @Test
    void git_permit_returns_after_the_response_idle_deadline_expires() throws Exception {
        CountDownLatch firstChunkWritten = new CountDownLatch(1);
        CountDownLatch finishBody = new CountDownLatch(1);
        RESPONSE_PLAN.set(exchange -> {
            if (UPSTREAM_REQUESTS.get() > 1) {
                sendOk(exchange);
                return;
            }
            streamGitBody(exchange, firstChunkWritten, finishBody);
        });

        StreamCapture capture = capture(startGitResponse());
        try {
            assertThat(firstChunkWritten.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(capture.firstBuffer.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(capture.terminated.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(capture.body()).isEqualTo("first");
            assertGitRequestSucceeds();
            assertThat(UPSTREAM_REQUESTS).hasValue(2);
        } finally {
            finishBody.countDown();
        }
    }

    @Test
    void sse_flushes_the_first_event_and_repeated_heartbeats_outlive_one_idle_window() throws Exception {
        CountDownLatch firstEventWritten = new CountDownLatch(1);
        CountDownLatch allowHeartbeats = new CountDownLatch(1);
        CountDownLatch heartbeatsWritten = new CountDownLatch(1);
        AtomicLong firstEventNanos = new AtomicLong();
        AtomicLong lastHeartbeatNanos = new AtomicLong();
        AtomicReference<IOException> heartbeatFailure = new AtomicReference<>();
        RESPONSE_PLAN.set(exchange -> {
            if (UPSTREAM_REQUESTS.get() > 1) {
                sendOk(exchange);
                return;
            }
            sendHeartbeats(exchange, firstEventWritten, allowHeartbeats, heartbeatsWritten,
                    firstEventNanos, lastHeartbeatNanos, heartbeatFailure);
        });

        StreamCapture capture = capture(startSseResponse());
        assertThat(firstEventWritten.await(10, TimeUnit.SECONDS)).isTrue();
        assertThat(capture.firstBuffer.await(10, TimeUnit.SECONDS)).isTrue();
        assertThat(capture.body()).isEqualTo("data: first\n\n");
        allowHeartbeats.countDown();

        assertThat(heartbeatsWritten.await(10, TimeUnit.SECONDS)).isTrue();
        assertThat(capture.completed.await(10, TimeUnit.SECONDS)).isTrue();
        assertThat(heartbeatFailure.get()).isNull();
        assertThat(lastHeartbeatNanos.get() - firstEventNanos.get())
                .isGreaterThan(TimeUnit.SECONDS.toNanos(2));
        assertThat(capture.body()).contains("data: first", ": heartbeat 1", ": heartbeat 2", ": heartbeat 3");
    }

    @Test
    void sse_idle_expiry_closes_the_stream_and_returns_its_permit() throws Exception {
        CountDownLatch firstEventWritten = new CountDownLatch(1);
        CountDownLatch keepOpen = new CountDownLatch(1);
        RESPONSE_PLAN.set(exchange -> {
            if (UPSTREAM_REQUESTS.get() > 1) {
                sendOk(exchange);
                return;
            }
            exchange.getResponseHeaders().set(HttpHeaders.CONTENT_TYPE, "text/event-stream");
            exchange.sendResponseHeaders(200, 0);
            try (OutputStream body = exchange.getResponseBody()) {
                body.write("data: first\n\n".getBytes(StandardCharsets.UTF_8));
                body.flush();
                firstEventWritten.countDown();
                await(keepOpen);
            }
        });

        StreamCapture capture = capture(startSseResponse());
        try {
            assertThat(firstEventWritten.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(capture.firstBuffer.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(capture.terminated.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(capture.body()).isEqualTo("data: first\n\n");
            client.get().uri(SSE_PATH)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + serviceToken())
                    .exchange().expectStatus().isOk()
                    .expectBody(String.class).isEqualTo("ok");
            assertThat(UPSTREAM_REQUESTS).hasValue(2);
        } finally {
            keepOpen.countDown();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"git", "sse"})
    void continuous_chunks_cannot_outlive_the_total_deadline_and_the_permit_returns(String profile) throws Exception {
        CountDownLatch stopWriting = new CountDownLatch(1);
        RESPONSE_PLAN.set(exchange -> {
            if (UPSTREAM_REQUESTS.get() > 1) {
                sendOk(exchange);
                return;
            }
            exchange.getResponseHeaders().set(HttpHeaders.CONTENT_TYPE,
                    "sse".equals(profile) ? "text/event-stream" : "application/octet-stream");
            exchange.sendResponseHeaders(200, 0);
            try (OutputStream body = exchange.getResponseBody()) {
                do {
                    body.write("data: heartbeat\n\n".getBytes(StandardCharsets.UTF_8));
                    body.flush();
                } while (!stopWriting.await(200, TimeUnit.MILLISECONDS));
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new IOException(exception);
            }
        });
        StreamCapture capture = capture("git".equals(profile) ? startGitResponse() : startSseResponse());
        try {
            assertThat(capture.firstBuffer.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(capture.terminated.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(capture.body().split("heartbeat").length).isGreaterThan(3);
            client.get().uri("git".equals(profile) ? GIT_PATH : SSE_PATH)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + serviceToken())
                    .exchange().expectStatus().isOk().expectBody(String.class).isEqualTo("ok");
            assertThat(UPSTREAM_REQUESTS).hasValue(2);
        } finally {
            stopWriting.countDown();
            capture.cancel();
        }
    }

    private FluxExchangeResult<DataBuffer> startGitResponse() {
        return client.get().uri(GIT_PATH)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + serviceToken())
                .exchange().expectStatus().isOk().returnResult(DataBuffer.class);
    }

    private FluxExchangeResult<DataBuffer> startSseResponse() {
        return client.get().uri(SSE_PATH)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + serviceToken())
                .exchange().expectStatus().isOk()
                .expectHeader().contentType("text/event-stream")
                .returnResult(DataBuffer.class);
    }

    private void assertGitRejectedAsOverloaded() {
        client.get().uri(GIT_PATH)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + serviceToken())
                .exchange().expectStatus().isEqualTo(503)
                .expectHeader().exists(HttpHeaders.RETRY_AFTER)
                .expectBody().jsonPath("$.type").isEqualTo(ErrorTypes.SERVICE_OVERLOADED.toString());
    }

    private void assertGitRequestSucceeds() {
        client.get().uri(GIT_PATH)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + serviceToken())
                .exchange().expectStatus().isOk().expectBody(String.class).isEqualTo("ok");
    }

    private String serviceToken() {
        return TokenFactory.service("assessment-client", SERVICE_ID, "assessment.git assessment.ai");
    }

    private static void streamGitBody(HttpExchange exchange, CountDownLatch firstChunkWritten,
                                      CountDownLatch finishBody) throws IOException {
        exchange.getResponseHeaders().set(HttpHeaders.CONTENT_TYPE, "application/octet-stream");
        exchange.sendResponseHeaders(200, 0);
        try (OutputStream body = exchange.getResponseBody()) {
            body.write("first".getBytes(StandardCharsets.UTF_8));
            body.flush();
            firstChunkWritten.countDown();
            await(finishBody);
            body.write("second".getBytes(StandardCharsets.UTF_8));
            body.flush();
        }
    }

    private static void sendHeartbeats(HttpExchange exchange, CountDownLatch firstEventWritten,
                                       CountDownLatch allowHeartbeats, CountDownLatch heartbeatsWritten,
                                       AtomicLong firstEventNanos, AtomicLong lastHeartbeatNanos,
                                       AtomicReference<IOException> heartbeatFailure) throws IOException {
        exchange.getResponseHeaders().set(HttpHeaders.CONTENT_TYPE, "text/event-stream");
        exchange.sendResponseHeaders(200, 0);
        try (OutputStream body = exchange.getResponseBody()) {
            body.write("data: first\n\n".getBytes(StandardCharsets.UTF_8));
            body.flush();
            firstEventNanos.set(System.nanoTime());
            firstEventWritten.countDown();
            await(allowHeartbeats);
            AtomicInteger count = new AtomicInteger();
            Runnable[] writeNext = new Runnable[1];
            writeNext[0] = () -> {
                try {
                    int index = count.incrementAndGet();
                    body.write((": heartbeat " + index + "\n\n").getBytes(StandardCharsets.UTF_8));
                    body.flush();
                    lastHeartbeatNanos.set(System.nanoTime());
                    if (index == 3) {
                        heartbeatsWritten.countDown();
                    } else {
                        HEARTBEAT_EXECUTOR.schedule(writeNext[0], 1200, TimeUnit.MILLISECONDS);
                    }
                } catch (IOException exception) {
                    heartbeatFailure.set(exception);
                    heartbeatsWritten.countDown();
                }
            };
            HEARTBEAT_EXECUTOR.schedule(writeNext[0], 1200, TimeUnit.MILLISECONDS);
            await(heartbeatsWritten);
        }
    }

    private static void sendOk(HttpExchange exchange) throws IOException {
        byte[] response = "ok".getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(200, response.length);
        try (OutputStream body = exchange.getResponseBody()) {
            body.write(response);
        }
    }

    private static void await(CountDownLatch latch) throws IOException {
        try {
            if (!latch.await(15, TimeUnit.SECONDS)) {
                throw new IOException("The transport lifecycle test latch timed out");
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IOException("The transport lifecycle test was interrupted", exception);
        }
    }

    private static HttpServer startUpstream() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(UPSTREAM_EXECUTOR);
            server.createContext("/", exchange -> {
                UPSTREAM_REQUESTS.incrementAndGet();
                try {
                    RESPONSE_PLAN.get().respond(exchange);
                } finally {
                    exchange.close();
                }
            });
            server.start();
            return server;
        } catch (IOException exception) {
            throw new IllegalStateException("Could not start the lifecycle upstream", exception);
        }
    }

    @FunctionalInterface
    private interface ExchangeHandler {

        void respond(HttpExchange exchange) throws IOException;
    }

    private static final class StreamCapture {

        private final ByteArrayOutputStream body = new ByteArrayOutputStream();
        private final CountDownLatch firstBuffer = new CountDownLatch(1);
        private final CountDownLatch completed = new CountDownLatch(1);
        private final CountDownLatch terminated = new CountDownLatch(1);
        private final AtomicReference<Throwable> failure = new AtomicReference<>();
        private final Disposable subscription;

        private StreamCapture(FluxExchangeResult<DataBuffer> response) {
            subscription = response.getResponseBody().subscribe(buffer -> {
                byte[] chunk = new byte[buffer.readableByteCount()];
                buffer.read(chunk);
                DataBufferUtils.release(buffer);
                synchronized (body) {
                    body.writeBytes(chunk);
                }
                firstBuffer.countDown();
            }, error -> {
                failure.set(error);
                terminated.countDown();
            }, () -> {
                completed.countDown();
                terminated.countDown();
            });
        }

        private String body() {
            synchronized (body) {
                return body.toString(StandardCharsets.UTF_8);
            }
        }

        private void cancel() {
            subscription.dispose();
        }
    }

    private StreamCapture capture(FluxExchangeResult<DataBuffer> response) {
        return new StreamCapture(response);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TransportProbeConfiguration {

        @Bean
        GlobalFilter transportTerminalProbe() {
            return new TransportTerminalProbe();
        }
    }

    private static final class TransportTerminalProbe implements GlobalFilter, Ordered {

        @Override
        public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
            Route route = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
            if (route == null || !route.getMetadata().containsKey(AssessmentTransportRoutes.METADATA_KEY)) {
                return chain.filter(exchange);
            }
            return chain.filter(exchange).doFinally(signal -> {
                CountDownLatch terminal = TRANSPORT_TERMINAL.get();
                if (terminal != null) {
                    terminal.countDown();
                }
            });
        }

        @Override
        public int getOrder() {
            return -3;
        }
    }
}
