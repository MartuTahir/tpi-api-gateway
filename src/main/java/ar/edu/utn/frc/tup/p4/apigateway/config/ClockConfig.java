package ar.edu.utn.frc.tup.p4.apigateway.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

/**
 * Exposes the UTC clock every component reads the time from, so tests can
 * replace it with {@link Clock#fixed} instead of waiting on the wall clock.
 */
@Configuration
public class ClockConfig {

    /**
     * The system clock in UTC: error timestamps are always ISO-8601 UTC.
     *
     * @return the UTC system clock
     */
    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }
}
