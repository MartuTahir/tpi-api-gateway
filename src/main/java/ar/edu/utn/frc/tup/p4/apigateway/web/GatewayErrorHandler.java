package ar.edu.utn.frc.tup.p4.apigateway.web;

import ar.edu.utn.frc.tup.p4.apigateway.constants.GatewayErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebExceptionHandler;
import org.springframework.web.util.DisconnectedClientHelper;
import reactor.core.publisher.Mono;

/**
 * Last link of the error contract: every escaped exception is rewritten into
 * an RFC 9457 response, matching the shape produced by every other cut. Runs
 * ahead of {@code DefaultErrorWebExceptionHandler}. The breaker's 503 is
 * handled separately by {@link FallbackController}.
 */
// It used to intercept only ResponseStatusException and re-throw the rest to
// Boot's handler, and that path was broken: the GatewayErrorAttributes bean
// hardcoded Boot 3's attribute key, so Boot's handler could not find the
// error and every unexpected exception came out as a 500 with no body and no
// Content-Type. Handling it here removes the dependency on that key.
// @Order(-2) places it before DefaultErrorWebExceptionHandler, which is at -1.
@Component
@Order(GatewayOrders.ERROR_HANDLER)
public class GatewayErrorHandler implements WebExceptionHandler {

    /** Class logger. */
    private static final Logger LOG = LoggerFactory.getLogger(GatewayErrorHandler.class);

    /** Writes every rejection this handler produces. */
    private final ProblemWriter problems;

    /**
     * Creates the handler with the writer of its responses.
     *
     * @param problemWriter writer of the problem responses
     */
    public GatewayErrorHandler(ProblemWriter problemWriter) {
        this.problems = problemWriter;
    }

    /**
     * Maps an escaped exception to the RFC 9457 contract. Overrides MUST keep
     * the three branches: delegate, debug-log disconnects, 500 the rest.
     * @param exchange current exchange; carries request metadata for logging.
     * @param ex       exception that escaped the pipeline.
     * @return a {@link Mono} completing after the rejection response.
     */
    @Override
    public Mono<Void> handle(ServerWebExchange exchange, Throwable ex) {
        if (ex instanceof ResponseStatusException rse) {
            return GatewayProblemHandler.handle(problems, exchange, rse);
        }

        // The client hung up: a browser navigating away mid-request, a dropped
        // mobile connection. Routine under load and not a gateway failure.
        // There is nobody left to answer, and reporting each one at ERROR with
        // a stack trace buries the failures that ARE unexpected -- the only
        // reason the log line below exists.
        //
        // The check is the framework's own (the same helper WebFlux uses for
        // its `DisconnectedClient` log category) rather than a local list of
        // exception types and messages, which differ per connector and per
        // platform and would silently stop matching.
        if (DisconnectedClientHelper.isClientDisconnectedException(ex)) {
            LOG.debug("CLIENT_DISCONNECTED {} {}", exchange.getRequest().getMethod(),
                    exchange.getRequest().getPath().value(), ex);
            return Mono.empty();
        }

        // Boot's handler is no longer reached, so nobody downstream will log
        // this. The stack trace of an unexpected 500 is the only evidence there
        // is of why it happened: it goes to the log, never to the body.
        LOG.error("UNEXPECTED_ERROR {} {}", exchange.getRequest().getMethod(),
                exchange.getRequest().getPath().value(), ex);

        return problems.write(exchange, GatewayErrorCode.INTERNAL_ERROR,
                HttpStatus.INTERNAL_SERVER_ERROR.getReasonPhrase(),
                "The request could not be processed.");
    }
}
