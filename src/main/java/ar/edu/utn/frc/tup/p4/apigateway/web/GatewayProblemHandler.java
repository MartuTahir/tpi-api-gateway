package ar.edu.utn.frc.tup.p4.apigateway.web;

import ar.edu.utn.frc.tup.p4.apigateway.constants.ErrorTypes;
import ar.edu.utn.frc.tup.p4.apigateway.constants.GatewayErrorCode;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * Maps {@link ResponseStatusException} to RFC 9457 Problem Details responses.
 * Details use fixed messages to avoid exposing sensitive internal information.
 */
public final class GatewayProblemHandler {

    /** Title of a status that has no standard reason phrase. */
    private static final String UNKNOWN_STATUS_TITLE = "Unexpected error";

    /** HTTP 403 Forbidden status code. */
    private static final int STATUS_FORBIDDEN = 403;

    /** HTTP 404 Not Found status code. */
    private static final int STATUS_NOT_FOUND = 404;

    /** HTTP 405 Method Not Allowed status code. */
    private static final int STATUS_METHOD_NOT_ALLOWED = 405;

    /** Private constructor for utility class. */
    private GatewayProblemHandler() {
    }

    /**
     * Translates a response status exception into a problem details response.
     *
     * @param writer the problem writer that renders the response
     * @param exchange the current server web exchange
     * @param rse the response status exception to map
     * @return a completion mono writing the problem details response
     */
    public static Mono<Void> handle(ProblemWriter writer, ServerWebExchange exchange,
                                    ResponseStatusException rse) {
        return switch (rse.getStatusCode().value()) {
            case STATUS_NOT_FOUND -> writer.write(exchange, GatewayErrorCode.ROUTE_NOT_FOUND,
                    "Route not found", "The requested route does not exist.");
            case STATUS_METHOD_NOT_ALLOWED -> writer.write(exchange,
                    GatewayErrorCode.METHOD_NOT_ALLOWED, "Method not allowed",
                    "The HTTP method is not allowed for this route.");
            case STATUS_FORBIDDEN -> writer.write(exchange, GatewayErrorCode.FORBIDDEN,
                    "Access denied", "You do not have permission to access this resource.");
            default -> generic(writer, exchange, rse.getStatusCode());
        };
    }

    // Any other status keeps its own value, even a non-standard one (499,
    // 520). Its code is the shared one for that status (an unmapped 5xx is
    // INTERNAL_ERROR, any other 4xx GATEWAY_REQUEST_REJECTED) and the type is
    // the one of that code: unexpected-error for those two.
    private static Mono<Void> generic(ProblemWriter writer, ServerWebExchange exchange,
                                      HttpStatusCode status) {
        GatewayErrorCode errorCode = GatewayErrorCode.fromType(ErrorTypes.UNEXPECTED_ERROR, status);
        HttpStatus known = HttpStatus.resolve(status.value());
        String title = known == null ? UNKNOWN_STATUS_TITLE : known.getReasonPhrase();
        return writer.withStatus(exchange, errorCode, status, title,
                "The request could not be processed.");
    }
}
