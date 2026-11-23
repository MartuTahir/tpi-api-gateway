package ar.edu.utn.frc.tup.p4.apigateway.web;

import ar.edu.utn.frc.tup.p4.apigateway.constants.GatewayErrorCode;
import ar.edu.utn.frc.tup.p4.apigateway.security.AgentAwareTimestampValidator;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.jwt.JwtValidationException;
import org.springframework.security.web.server.ServerAuthenticationEntryPoint;
import org.springframework.security.web.server.authorization.ServerAccessDeniedHandler;

/**
 * Builds the two Security-chain rejection handlers, both under the same
 * RFC 9457 contract as the rest of the pipeline.
 */
public final class SecurityProblemHandlers {

    // The TWO ways the Security chain cuts a request, in one single place
    // and with the same RFC 9457 contract as the rest of the pipeline.
    //
    // - No token or invalid token (signature, exp, iss) -> 401
    //   not-authenticated. The body does NOT name the claim that failed:
    //   that goes only to the log (DEC-44).
    // - Authenticated but no access -> 403 access-denied, with a fixed,
    //   sanitized message.

    private SecurityProblemHandlers() {
    }

    /**
     * Builds the entry point invoked when authentication is missing or
     * invalid, responding with a 401 problem detail.
     *
     * @param writer the problem writer that renders the 401
     * @return the entry point to wire into the security filter chain
     */
    public static ServerAuthenticationEntryPoint authenticationEntryPoint(ProblemWriter writer) {
        return (exchange, denied) -> isExpiredAgent(denied)
                ? writer.write(exchange, GatewayErrorCode.GATEWAY_AGENT_TOKEN_EXPIRED,
                        "Agent token expired", "The agent token expired; exchange the PAT again.")
                : writer.write(exchange, GatewayErrorCode.UNAUTHENTICATED,
                        "Not authenticated", "The token is invalid or absent.");
    }

    private static boolean isExpiredAgent(AuthenticationException denied) {
        return denied.getCause() instanceof JwtValidationException invalid
                && invalid.getErrors().stream()
                .anyMatch(e -> AgentAwareTimestampValidator.EXPIRED_ERROR_CODE.equals(e.getErrorCode()));
    }

    /**
     * Builds the handler invoked when an authenticated caller lacks access,
     * responding with a 403 problem detail.
     *
     * @param writer the problem writer that renders the 403
     * @return the handler to wire into the security filter chain
     */
    public static ServerAccessDeniedHandler accessDeniedHandler(ProblemWriter writer) {
        return (exchange, denied) -> writer.write(exchange, GatewayErrorCode.FORBIDDEN,
                "Access denied", "You do not have permission to access this resource.");
    }
}
