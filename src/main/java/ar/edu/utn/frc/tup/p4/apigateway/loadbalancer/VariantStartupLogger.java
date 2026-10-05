package ar.edu.utn.frc.tup.p4.apigateway.loadbalancer;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.VariantProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * Logs the variant settings once at startup, with the flag on or off, so a
 * deployment can be audited from its log.
 */
@Component
public class VariantStartupLogger implements ApplicationRunner {

    /** Logger of the startup line. */
    private static final Logger LOG = LoggerFactory.getLogger(VariantStartupLogger.class);

    /** The variant settings. */
    private final VariantProperties properties;

    /**
     * Creates the logger.
     *
     * @param variantProperties the variant settings
     */
    public VariantStartupLogger(VariantProperties variantProperties) {
        this.properties = variantProperties;
    }

    /**
     * Writes the startup line.
     *
     * @param args application arguments, unused
     */
    @Override
    public void run(ApplicationArguments args) {
        LOG.info("VARIANTS enabled={} hints={} excludedServices={} laneTimeout={}",
                properties.enabled(), properties.hints(), properties.excludedServices(), properties.laneTimeout());
    }
}
