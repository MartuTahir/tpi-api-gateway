package ar.edu.utn.frc.tup.p4.apigateway.support;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Base for the variant-routing integration tests: the instances of {@link VariantInstancesTest}
 * plus the usual allowlist, no excluded services and a single bulkhead permit per lane.
 */
public abstract class VariantGatewayTest extends VariantInstancesTest {

    @DynamicPropertySource
    static void variantSettings(DynamicPropertyRegistry r) {
        r.add("gateway.variants.hints", () -> "ramiro,qa,martina,broken,solo,nobody");
        r.add("gateway.variants.excluded-services", () -> "");
        // One permit per destination lane: the P3 test needs the variant lane
        // saturated without touching the stable one.
        r.add("gateway.bulkhead.max-concurrent-calls", () -> "1");
    }
}
