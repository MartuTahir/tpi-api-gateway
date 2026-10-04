package ar.edu.utn.frc.tup.p4.apigateway.loadbalancer;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.VariantProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The startup line states the flag, the allowlist and the exclusions.
 */
@ExtendWith(OutputCaptureExtension.class)
class VariantStartupLoggerTest {

    @Test
    void logs_the_flag_the_hints_and_the_exclusions(CapturedOutput output) {
        new VariantStartupLogger(new VariantProperties(true, null, List.of("ramiro"), null)).run(null);

        assertThat(output.getAll())
                .contains("VARIANTS enabled=true hints=[ramiro] excludedServices=[users-service]");
    }
}
