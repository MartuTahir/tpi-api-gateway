package ar.edu.utn.frc.tup.p4.apigateway.integration;

import ar.edu.utn.frc.tup.p4.apigateway.support.AbstractGatewayTest;
import ar.edu.utn.frc.tup.p4.apigateway.support.TokenFactory;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DefaultDataBufferFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.reactive.function.BodyInserters;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/** A streaming-capable upstream proves the first request bytes arrive before upload completion. */
@TestPropertySource(properties = "assessment.transport.test-profile=streaming")
class AssessmentGitStreamingIT extends AbstractGatewayTest {

    private static final String GIT_PATH = "/api/practical-challenge/assessment/git/git-receive-pack";
    private static final String SERVICE_ID = "practical-challenge-service";
    private static final StreamingUpstream UPSTREAM = new StreamingUpstream();

    @DynamicPropertySource
    public static void properties(DynamicPropertyRegistry registry) {
        AbstractGatewayTest.properties(registry);
        registry.add("spring.cloud.discovery.client.simple.instances.practical-challenge-service[0].uri",
                UPSTREAM::baseUrl);
    }

    @AfterAll
    static void stopUpstream() {
        UPSTREAM.stop();
    }

    @Test
    void twenty_megabyte_push_streams_and_outlives_the_ordinary_three_second_deadline() {
        int totalSize = 20 * 1024 * 1024;
        byte[] firstChunk = new byte[8192];
        byte[] remaining = new byte[totalSize - firstChunk.length];
        Flux<DataBuffer> body = Flux.concat(
                Mono.just(DefaultDataBufferFactory.sharedInstance.wrap(firstChunk)),
                Mono.fromCallable(() -> UPSTREAM.remainingBuffer(remaining)).subscribeOn(Schedulers.boundedElastic()));
        UPSTREAM.delayResponseHeaders(Duration.ofSeconds(4));

        client.post().uri(GIT_PATH)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TokenFactory.service(
                        "assessment-client", SERVICE_ID, "assessment.git"))
                .contentType(MediaType.parseMediaType("application/x-git-receive-pack-request"))
                .body(BodyInserters.fromDataBuffers(body))
                .exchange()
                .expectStatus().isOk()
                .expectBody(String.class).isEqualTo("ok");

        assertThat(UPSTREAM.receivedBytes()).isEqualTo(totalSize);
        assertThat(UPSTREAM.requestPath()).isEqualTo(GIT_PATH);
        assertThat(UPSTREAM.contentType()).isEqualTo("application/x-git-receive-pack-request");
    }

    private static final class StreamingUpstream {

        private final HttpServer server;
        private final AtomicLong bytesReceived = new AtomicLong();
        private final AtomicReference<String> path = new AtomicReference<>();
        private final AtomicReference<String> contentType = new AtomicReference<>();
        private volatile CountDownLatch firstChunk = new CountDownLatch(1);
        private volatile long headerDelayMillis;

        private StreamingUpstream() {
            try {
                server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
                server.createContext("/", this::receive);
                server.start();
            } catch (IOException exception) {
                throw new IllegalStateException("Could not start the streaming upstream", exception);
            }
        }

        private String baseUrl() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        private void receive(HttpExchange exchange) throws IOException {
            path.set(exchange.getRequestURI().toString());
            contentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
            try (InputStream requestBody = exchange.getRequestBody()) {
                byte[] buffer = new byte[16 * 1024];
                int read = requestBody.read(buffer);
                if (read > 0) {
                    bytesReceived.addAndGet(read);
                    firstChunk.countDown();
                }
                while (read >= 0) {
                    read = requestBody.read(buffer);
                    if (read > 0) {
                        bytesReceived.addAndGet(read);
                    }
                }
                if (headerDelayMillis > 0) {
                    Thread.sleep(headerDelayMillis);
                }
                byte[] response = "ok".getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, response.length);
                try (OutputStream output = exchange.getResponseBody()) {
                    output.write(response);
                }
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted while delaying upstream response headers", exception);
            } finally {
                exchange.close();
            }
        }

        private DataBuffer remainingBuffer(byte[] bytes) {
            try {
                if (!firstChunk.await(10, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("The first upload chunk did not reach the upstream in time");
                }
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while waiting for upstream streaming", exception);
            }
            return DefaultDataBufferFactory.sharedInstance.wrap(bytes);
        }

        private long receivedBytes() {
            return bytesReceived.get();
        }

        private String requestPath() {
            return path.get();
        }

        private String contentType() {
            return contentType.get();
        }

        private void delayResponseHeaders(Duration delay) {
            headerDelayMillis = delay.toMillis();
        }

        private void stop() {
            server.stop(0);
        }
    }
}
