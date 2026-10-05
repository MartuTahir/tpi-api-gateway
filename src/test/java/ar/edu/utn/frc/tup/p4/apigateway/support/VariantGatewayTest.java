package ar.edu.utn.frc.tup.p4.apigateway.support;

import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Base for the variant-routing integration tests on top of
 * {@link AbstractGatewayTest}.
 *
 * <p>
 * It adds four instances to users-service on top of the stable one inherited
 * from the base: two with hint {@code ramiro}, one with the CSV hints
 * {@code qa,martina} and one with hint {@code broken}. Cursos-service becomes a
 * service with ONLY a hinted instance ({@code solo}), which is the rule 5
 * scenario. The extra instances point at their own MockWebServer so a test can
 * tell which instance received each attempt.
 *
 * <p>
 * The class does NOT set {@code gateway.variants.enabled}: each concrete IT
 * declares it, so the same instance map can be reused to prove the flag-off
 * behaviour.
 */
public abstract class VariantGatewayTest extends AbstractGatewayTest {

    /** First ramiro instance. */
    protected static final MockWebServer RAMIRO_A;

    /** Second ramiro instance, so a retry can land on a sibling with the same hint. */
    protected static final MockWebServer RAMIRO_B;

    /** Instance with two declared hints. */
    protected static final MockWebServer QA;

    /** The variant a test deliberately breaks. */
    protected static final MockWebServer BROKEN;

    static {
        RAMIRO_A = okServer();
        RAMIRO_B = okServer();
        QA = okServer();
        BROKEN = okServer();
    }

    private static MockWebServer okServer() {
        MockWebServer server = new MockWebServer();
        server.setDispatcher(okDispatcher());
        try {
            server.start();
        } catch (IOException e) {
            throw new IllegalStateException("Could not start a variant MockWebServer", e);
        }
        return server;
    }

    private static Dispatcher okDispatcher() {
        return new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                return new MockResponse().setResponseCode(200).setBody("ok");
            }
        };
    }

    @DynamicPropertySource
    static void variantInstances(DynamicPropertyRegistry r) {
        r.add("gateway.variants.hints", () -> "ramiro,qa,martina,broken,solo,nobody");
        r.add("gateway.variants.excluded-services", () -> "");
        // One permit per destination lane: the P3 test needs the variant lane
        // saturated without touching the stable one.
        r.add("gateway.bulkhead.max-concurrent-calls", () -> "1");

        r.add("spring.cloud.discovery.client.simple.instances.users-service[0].instance-id",
                () -> "users-stable");
        addInstance(r, 1, RAMIRO_A, "users-ramiro-a", "ramiro");
        addInstance(r, 2, RAMIRO_B, "users-ramiro-b", "ramiro");
        addInstance(r, 3, QA, "users-qa", "qa,martina");
        addInstance(r, 4, BROKEN, "users-broken", "broken");

        r.add("spring.cloud.discovery.client.simple.instances.cursos-service[0].instance-id",
                () -> "users-cursos");
        r.add("spring.cloud.discovery.client.simple.instances.cursos-service[0].metadata.hint",
                () -> "solo");
    }

    private static void addInstance(DynamicPropertyRegistry r, int index, MockWebServer server,
                                    String instanceId, String hints) {
        String prefix = "spring.cloud.discovery.client.simple.instances.users-service[" + index + "]";
        r.add(prefix + ".uri", () -> server.url("/").toString());
        r.add(prefix + ".instance-id", () -> instanceId);
        r.add(prefix + ".metadata.hint", () -> hints);
    }

    /**
     * Restores the default 200 dispatcher and drains every variant server
     * before each test, so a leftover request cannot be attributed to the next
     * one. The shared destination is drained by the base.
     */
    @BeforeEach
    void resetVariantServers() throws InterruptedException {
        for (MockWebServer server : List.of(RAMIRO_A, RAMIRO_B, QA, BROKEN)) {
            server.setDispatcher(okDispatcher());
            while (server.takeRequest(1, TimeUnit.MILLISECONDS) != null) {
                // drain
            }
        }
    }

    /**
     * Consumes the last request that arrived at a variant server.
     *
     * @param server server to read from
     * @return the request received within the timeout
     */
    protected static RecordedRequest requestTo(MockWebServer server) throws InterruptedException {
        RecordedRequest request = server.takeRequest(5, TimeUnit.SECONDS);
        if (request == null) {
            throw new AssertionError("No request reached " + server);
        }
        return request;
    }

    /**
     * Reads from whichever ramiro instance received the request.
     *
     * @return the recorded request
     */
    protected static RecordedRequest requestToAnyRamiro() throws InterruptedException {
        RecordedRequest request = RAMIRO_A.takeRequest(2, TimeUnit.SECONDS);
        return request != null ? request : requestTo(RAMIRO_B);
    }

}
