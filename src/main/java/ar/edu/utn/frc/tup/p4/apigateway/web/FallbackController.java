package ar.edu.utn.frc.tup.p4.apigateway.web;

import ar.edu.utn.frc.tup.p4.apigateway.constants.GatewayErrorCode;
import ar.edu.utn.frc.tup.p4.apigateway.config.properties.ResilienceProperties;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.Locale;

/**
 * Handles circuit-breaker forwards with the gateway's uniform error format.
 * The unavailable destination comes from the resolved route because the
 * fallback path contains a shared literal rather than the service identifier.
 */
// The /fallback/{serviceId} path comes from the CircuitBreaker filter's
// fallbackUri, a literal shared by every route (forward:/fallback/servicio).
// The serviceId in the path is NOT the destination: it is the word
// "servicio". The real destination is read from the resolved route, which
// stays in the exchange attributes after the forward.
@RestController
public class FallbackController {

    /** Resilience settings used to construct fallback responses. */
    private final ResilienceProperties resilience;

    /** Writes the fallback responses. */
    private final ProblemWriter problems;

    /**
     * Creates the fallback controller with its resilience settings.
     *
     * @param resilienceProperties resilience response settings
     * @param problemWriter writer of the 404 and 503 problem responses
     */
    public FallbackController(ResilienceProperties resilienceProperties, ProblemWriter problemWriter) {
        this.resilience = resilienceProperties;
        this.problems = problemWriter;
    }

    /**
     * Handles a circuit-breaker forward while preserving its original method.
     *
     * @param serviceId shared fallback path value
     * @param exchange current server exchange containing the resolved route
     * @return completion signal for the fallback response
     */
    @Operation(summary = "INTERNO - destino del circuit breaker",
               description = """
                       **No se llama directo.** Es a donde el filtro CircuitBreaker hace
                       `forward:` cuando el destino real esta caido, y su respuesta es el 503
                       que termina viendo el cliente que pidio OTRA ruta.

                       Invocarlo a mano devuelve **404** `route-not-found`, no 503, y es a
                       proposito: sin una ruta resuelta en el exchange no hay destino caido que
                       reportar. Contestar 503 permitiria enumerar servicios y ensuciaria el
                       monitoreo con caidas falsas.

                       Aparece una vez por verbo porque el forward conserva el metodo original
                       del request.""")
    @ApiResponse(responseCode = "503", description = """
            `type`: `service-unavailable`. El destino no responde. Trae `Retry-After`, y
            nombra al servicio REAL -no la palabra "servicio" del path-, porque decirle a un
            equipo que "el servicio 'servicio' no responde" lo manda a buscar algo que no
            existe.""")
    @ApiResponse(responseCode = "404", description = """
            `type`: `route-not-found`. Llamada directa, sin ruta resuelta. El `serviceId` del
            path NO se copia al cuerpo: es input crudo.""")
    // No `method` attribute on purpose: the breaker's forward preserves the
    // original verb, so any of them can land here. Adding method = GET to
    // "clean up the documentation" would break the fallback of every POST,
    // PATCH and DELETE.
    @RequestMapping("/fallback/{serviceId}")
    public Mono<Void> fallback(@PathVariable String serviceId, ServerWebExchange exchange) {
        if (exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR) == null) {
            // DIRECT invocation, not the breaker's forward: the forward runs
            // over the already-routed exchange and keeps GATEWAY_ROUTE_ATTR.
            // With no resolved route there is no down destination to report —
            // answering 503 here would allow enumerating services and would
            // pollute monitoring with false outages. It is a plain 404, with
            // the common type.
            // The serviceId in the path is NOT copied to the body: it is raw
            // input.
            return problems.write(exchange, GatewayErrorCode.ROUTE_NOT_FOUND,
                    "Route not found", "The requested route does not exist.");
        }
        String destination = realDestination(exchange, serviceId);
        return problems.withRetryAfter(exchange, GatewayErrorCode.SERVICE_UNAVAILABLE,
                "Service unavailable",
                "The service '" + destination + "' is not responding. Retry in a few seconds.",
                resilience.fallbackRetryAfter());
    }

    /**
     * Resolves the actual destination from the routed exchange.
     *
     * @param exchange current server exchange containing the resolved route
     * @param fallbackPathVariable fallback value when no route host is present
     * @return lower-case route host or the fallback path value
     */
    private String realDestination(ServerWebExchange exchange, String fallbackPathVariable) {
        Route route = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
        if (route != null && route.getUri().getHost() != null) {
            return route.getUri().getHost().toLowerCase(Locale.ROOT);
        }
        return fallbackPathVariable;
    }
}
