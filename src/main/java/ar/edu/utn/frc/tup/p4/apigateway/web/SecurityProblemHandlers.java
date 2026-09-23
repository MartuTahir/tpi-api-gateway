package ar.edu.utn.frc.tup.p4.apigateway.web;

import ar.edu.utn.frc.tup.p4.apigateway.constants.ErrorTypes;
import org.springframework.http.HttpStatus;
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
     * @return the entry point to wire into the security filter chain
     */
    public static ServerAuthenticationEntryPoint authenticationEntryPoint() {
        return (exchange, denied) -> ProblemDetails.write(exchange, HttpStatus.UNAUTHORIZED,
                ErrorTypes.NOT_AUTHENTICATED, "Not authenticated",
                "The token is invalid or absent.");
    }

    /**
     * Builds the handler invoked when an authenticated caller lacks access,
     * responding with a 403 problem detail.
     *
     * @return the handler to wire into the security filter chain
     */
    public static ServerAccessDeniedHandler accessDeniedHandler() {
        return (exchange, denied) -> ProblemDetails.write(exchange, HttpStatus.FORBIDDEN,
                ErrorTypes.ACCESS_DENIED, "Access denied",
                "You do not have permission to access this resource.");
    }
}
