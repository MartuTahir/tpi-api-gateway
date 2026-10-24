package ar.edu.utn.frc.tup.p4.apigateway.integration;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.TeacherGitTransportProperties;
import ar.edu.utn.frc.tup.p4.apigateway.constants.ErrorTypes;
import ar.edu.utn.frc.tup.p4.apigateway.support.AbstractGatewayTest;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.reactive.server.FluxExchangeResult;
import org.springframework.web.reactive.function.BodyInserters;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;

/**
 * Proves the teacher transport is not capped by the generic 3 s route, streams
 * both directions, releases its independent permit after the full response,
 * and is not retried.
 */
@TestPropertySource(properties = {
        "gateway.teacher-git-transport.git-max-concurrent=1",
        "gateway.teacher-git-transport.git-response-idle-timeout=2s"
})
class TeacherGitTransportIT extends AbstractGatewayTest {

    private static final String SERVICE_ID = "practical-challenge-service";
    private static final String REPO = "/api/practical-challenge/challenges/"
            + "11111111-1111-4111-8111-111111111111/git-local/repository.git";
    private static final String INFO_REFS = REPO + "/info/refs?service=git-upload-pack";
    private static final String UPLOAD_PACK = REPO + "/git-upload-pack";
    private static final String BASIC = "Basic " + Base64.getEncoder()
            .encodeToString("teacher-git:opaque-device-secret".getBytes(StandardCharsets.UTF_8));

    private static final AtomicInteger UPSTREAM_REQUESTS = new AtomicInteger();
    private static final AtomicReference<ExchangeHandler> PLAN =
            new AtomicReference<>(TeacherGitTransportIT::sendOk);
    private static final CountDownLatch FIRST_UPLOAD_CHUNK = new CountDownLatch(1);
    private static final AtomicLong UPLOAD_BYTES = new AtomicLong();
    private static final ExecutorService UPSTREAM_EXECUTOR = Executors.newCachedThreadPool(task -> {
        Thread thread = new Thread(task, "teacher-git-upstream");
        thread.setDaemon(true);
        return thread;
    });
    private static final HttpServer UPSTREAM = startUpstream();

    @MockitoSpyBean
    private TeacherGitTransportProperties properties;

    @DynamicPropertySource
    public static void properties(DynamicPropertyRegistry registry) {
        AbstractGatewayTest.properties(registry);
        registry.add("spring.cloud.discovery.client.simple.instances.practical-challenge-service[0].uri",
                () -> "http://127.0.0.1:" + UPSTREAM.getAddress().getPort());
    }

    @BeforeEach
    void resetUpstream() {
        // Keep startup validation real; shorten the total deadline so idle/cancel tests stay fast.
        doReturn(Duration.ofSeconds(8)).when(properties).gitMaxDuration();
        doReturn(52428800L).when(properties).maxRequestBytes();
        UPSTREAM_REQUESTS.set(0);
        PLAN.set(TeacherGitTransportIT::sendOk);
        UPLOAD_BYTES.set(0);
    }

    @AfterAll
    static void stopUpstream() {
        UPSTREAM.stop(0);
        UPSTREAM_EXECUTOR.shutdownNow();
    }

    @Test
    void response_headers_delayed_more_than_three_seconds_are_not_cut() {
        PLAN.set(exchange -> {
            sleep(4000);
            sendOk(exchange);
        });

        client.get().uri(INFO_REFS)
                .header(HttpHeaders.AUTHORIZATION, BASIC)
                .exchange().expectStatus().isOk().expectBody(String.class).isEqualTo("ok");
    }

    @Test
    void a_chunked_upload_streams_to_the_destination_without_aggregation() {
        int total = 8 * 1024 * 1024;
        byte[] first = new byte[8192];
        byte[] rest = new byte[total - first.length];
        PLAN.set(TeacherGitTransportIT::receiveStream);
        Flux<DataBuffer> body = Flux.concat(
                Mono.just(org.springframework.core.io.buffer.DefaultDataBufferFactory.sharedInstance.wrap(first)),
                Mono.fromCallable(() -> {
                    await(FIRST_UPLOAD_CHUNK);
                    return org.springframework.core.io.buffer.DefaultDataBufferFactory.sharedInstance.wrap(rest);
                }).subscribeOn(Schedulers.boundedElastic()));

        client.post().uri(UPLOAD_PACK)
                .header(HttpHeaders.AUTHORIZATION, BASIC)
                .contentType(MediaType.parseMediaType("application/x-git-upload-pack-request"))
                .body(BodyInserters.fromDataBuffers(body))
                .exchange().expectStatus().isOk().expectBody(String.class).isEqualTo("ok");

        assertThat(UPLOAD_BYTES).hasValue(total);
    }

    @Test
    void the_response_idle_deadline_closes_the_stream_and_returns_the_permit() throws Exception {
        CountDownLatch firstChunk = new CountDownLatch(1);
        CountDownLatch hold = new CountDownLatch(1);
        PLAN.set(exchange -> {
            if (UPSTREAM_REQUESTS.get() > 1) {
                sendOk(exchange);
                return;
            }
            exchange.getResponseHeaders().set(HttpHeaders.CONTENT_TYPE, "application/octet-stream");
            exchange.sendResponseHeaders(200, 0);
            try (OutputStream body = exchange.getResponseBody()) {
                body.write("first".getBytes(StandardCharsets.UTF_8));
                body.flush();
                firstChunk.countDown();
                await(hold);
            }
        });

        StreamCapture capture = capture(client.get().uri(INFO_REFS)
                .header(HttpHeaders.AUTHORIZATION, BASIC)
                .exchange().expectStatus().isOk().returnResult(DataBuffer.class));
        try {
            assertThat(firstChunk.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(capture.firstBuffer.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(capture.terminated.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(capture.body()).isEqualTo("first");
            assertGitRequestSucceeds();
        } finally {
            hold.countDown();
        }
    }

    @Test
    void saturation_answers_503_with_retry_after_and_recovers_after_completion() throws Exception {
        CountDownLatch reached = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        PLAN.set(exchange -> {
            if (UPSTREAM_REQUESTS.get() > 1) {
                sendOk(exchange);
                return;
            }
            reached.countDown();
            await(release);
            sendOk(exchange);
        });

        java.util.concurrent.CompletableFuture<Void> inFlight = java.util.concurrent.CompletableFuture.runAsync(
                () -> client.get().uri(INFO_REFS)
                        .header(HttpHeaders.AUTHORIZATION, BASIC)
                        .exchange().expectStatus().isOk());
        try {
            assertThat(reached.await(10, TimeUnit.SECONDS)).isTrue();
            client.get().uri(INFO_REFS)
                    .header(HttpHeaders.AUTHORIZATION, BASIC)
                    .exchange().expectStatus().isEqualTo(503)
                    .expectHeader().exists(HttpHeaders.RETRY_AFTER)
                    .expectBody().jsonPath("$.type").isEqualTo(ErrorTypes.SERVICE_OVERLOADED.toString());
        } finally {
            release.countDown();
        }
        inFlight.get(10, TimeUnit.SECONDS);
        assertGitRequestSucceeds();
    }

    @Test
    void a_client_cancellation_returns_the_permit() throws Exception {
        CountDownLatch firstChunk = new CountDownLatch(1);
        CountDownLatch hold = new CountDownLatch(1);
        PLAN.set(exchange -> {
            if (UPSTREAM_REQUESTS.get() > 1) {
                sendOk(exchange);
                return;
            }
            exchange.getResponseHeaders().set(HttpHeaders.CONTENT_TYPE, "application/octet-stream");
            exchange.sendResponseHeaders(200, 0);
            try (OutputStream body = exchange.getResponseBody()) {
                body.write("first".getBytes(StandardCharsets.UTF_8));
                body.flush();
                firstChunk.countDown();
                await(hold);
            }
        });

        StreamCapture capture = capture(client.get().uri(INFO_REFS)
                .header(HttpHeaders.AUTHORIZATION, BASIC)
                .exchange().expectStatus().isOk().returnResult(DataBuffer.class));
        try {
            assertThat(firstChunk.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(capture.firstBuffer.await(10, TimeUnit.SECONDS)).isTrue();
            client.get().uri(INFO_REFS).header(HttpHeaders.AUTHORIZATION, BASIC)
                    .exchange().expectStatus().isEqualTo(503);
            capture.cancel();
            awaitGitCapacity();
        } finally {
            hold.countDown();
        }
    }

    @Test
    void both_fixed_and_chunked_uploads_are_rejected_when_the_byte_limit_is_exceeded() {
        doReturn(1024L).when(properties).maxRequestBytes();
        PLAN.set(TeacherGitTransportIT::receiveStream);
        client.post().uri(UPLOAD_PACK).header(HttpHeaders.AUTHORIZATION, BASIC)
                .bodyValue(new byte[2048]).exchange().expectStatus().isEqualTo(413);
        Flux<DataBuffer> chunks = Flux.range(0, 4).map(index ->
                org.springframework.core.io.buffer.DefaultDataBufferFactory.sharedInstance.wrap(new byte[600]));
        client.post().uri(UPLOAD_PACK).header(HttpHeaders.AUTHORIZATION, BASIC)
                .body(BodyInserters.fromDataBuffers(chunks)).exchange().expectStatus().isEqualTo(413);
        assertGitRequestSucceeds();
    }

    @Test
    void upstream_disconnect_before_headers_returns_503_with_retry_after() {
        PLAN.set(HttpExchange::close);
        client.get().uri(INFO_REFS).header(HttpHeaders.AUTHORIZATION, BASIC)
                .exchange().expectStatus().isEqualTo(503).expectHeader().exists(HttpHeaders.RETRY_AFTER);
        PLAN.set(TeacherGitTransportIT::sendOk);
        assertGitRequestSucceeds();
    }

    @Test
    void total_timeout_releases_capacity_before_headers() {
        doReturn(Duration.ofMillis(200)).when(properties).gitMaxDuration();
        PLAN.set(exchange -> { sleep(500); sendOk(exchange); });
        client.get().uri(INFO_REFS).header(HttpHeaders.AUTHORIZATION, BASIC)
                .exchange().expectStatus().isEqualTo(504);
        PLAN.set(TeacherGitTransportIT::sendOk);
        doReturn(Duration.ofSeconds(8)).when(properties).gitMaxDuration();
        assertGitRequestSucceeds();
    }

    private void awaitGitCapacity() throws InterruptedException {
        for (int attempt = 0; attempt < 100; attempt++) {
            var response = client.get().uri(INFO_REFS).header(HttpHeaders.AUTHORIZATION, BASIC)
                    .exchange().expectBody(String.class).returnResult();
            if (response.getStatus().value() == 200) {
                assertThat(response.getResponseBody()).isEqualTo("ok");
                return;
            }
            assertThat(response.getStatus().value()).isEqualTo(503);
            Thread.sleep(20);
        }
        throw new AssertionError("Teacher Git capacity was not released after cancellation");
    }

    private void assertGitRequestSucceeds() {
        client.get().uri(INFO_REFS)
                .header(HttpHeaders.AUTHORIZATION, BASIC)
                .exchange().expectStatus().isOk().expectBody(String.class).isEqualTo("ok");
    }

    private StreamCapture capture(FluxExchangeResult<DataBuffer> response) {
        return new StreamCapture(response);
    }

    private static void receiveStream(HttpExchange exchange) throws IOException {
        try (InputStream body = exchange.getRequestBody()) {
            byte[] buffer = new byte[16 * 1024];
            int read = body.read(buffer);
            if (read > 0) {
                UPLOAD_BYTES.addAndGet(read);
                FIRST_UPLOAD_CHUNK.countDown();
            }
            while (read >= 0) {
                read = body.read(buffer);
                if (read > 0) {
                    UPLOAD_BYTES.addAndGet(read);
                }
            }
        }
        sendOk(exchange);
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
                throw new IOException("The teacher transport latch timed out");
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IOException("The teacher transport test was interrupted", exception);
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }

    private static HttpServer startUpstream() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(UPSTREAM_EXECUTOR);
            server.createContext("/", exchange -> {
                UPSTREAM_REQUESTS.incrementAndGet();
                try {
                    PLAN.get().respond(exchange);
                } finally {
                    exchange.close();
                }
            });
            server.start();
            return server;
        } catch (IOException exception) {
            throw new IllegalStateException("Could not start the teacher transport upstream", exception);
        }
    }

    @FunctionalInterface
    private interface ExchangeHandler {

        void respond(HttpExchange exchange) throws IOException;
    }

    private static final class StreamCapture {

        private final ByteArrayOutputStream body = new ByteArrayOutputStream();
        private final CountDownLatch firstBuffer = new CountDownLatch(1);
        private final CountDownLatch terminated = new CountDownLatch(1);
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
            }, error -> terminated.countDown(), terminated::countDown);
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
}
