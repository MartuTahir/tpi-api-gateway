package ar.edu.utn.frc.tup.p4.apigateway.config.properties;

import jakarta.validation.constraints.NotEmpty;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.util.List;

/**
 * Routes an account that is NOT enabled may still call. Adding a prefix here
 * (or via env) is preferred over code changes when a new micro ships onboarding.
 *
 * @param exemptPrefixes non-empty URI prefixes exempt from the account gate,
 *                       configured via {@code gateway.account-gate.exempt-prefixes}.
 */
@Validated
@ConfigurationProperties(prefix = "gateway.account-gate")
public record AccountGateProperties(@NotEmpty List<String> exemptPrefixes) {
}
