package ar.edu.utn.frc.tup.p4.apigateway.web;

import ar.edu.utn.frc.tup.p4.apigateway.constants.GatewayErrorCode;
import ar.edu.utn.frc.tup.p4.apigateway.constants.IdentityHeaders;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The ONLY way the Gateway cuts a request: an RFC 9457 body carrying the
 * shared error contract ({@code code}, {@code params}, {@code errors},
 * {@code timestamp}), the same one users-service answers with.
 */
// A filter writing its own response body breaks the uniformity of the error
// contract, and the frontend ends up with one handling branch per filter.
// See docs/ERROR-CODES.md for the code catalog. Javadoc kept whole: every
// method needs one @param per argument, which PMD counts as oversized.
@SuppressWarnings("PMD.CommentSize")
@Component
public class ProblemWriter {

    /**
     * Exchange attribute where a filter leaves extra root keys for the body.
     * They are merged without overriding the contract keys, and removed once
     * read so they cannot leak into a later response of the same exchange.
     */
    public static final String ATTR_EXTRAS = "gateway.problemExtras";

    /** Params key with the Retry-After seconds; camelCase, as in users. */
    public static final String PARAM_RETRY_AFTER_SECONDS = "retryAfterSeconds";

    /** Shared Jackson mapper used to serialize RFC 9457 bodies. */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** Source of the {@code timestamp} member. */
    private final Clock clock;

    /**
     * Creates the writer Spring injects: timestamps come from the UTC system
     * clock. There is deliberately no global Clock bean.
     */
    @Autowired
    public ProblemWriter() {
        this(Clock.systemUTC());
    }

    /**
     * Creates the writer with an explicit clock, for tests.
     *
     * @param timeSource clock used for the {@code timestamp} member
     */
    public ProblemWriter(Clock timeSource) {
        this.clock = timeSource;
    }

    /**
     * Writes the problem of {@code code} with its default status and no params.
     *
     * @param exchange current exchange; its response is written
     * @param code     error code; also gives the type and the status
     * @param title    short human-readable title of the error class
     * @param detail   specific explanation for this occurrence
     * @return Mono completing when the response is fully written
     */
    public Mono<Void> write(ServerWebExchange exchange, GatewayErrorCode code,
                            String title, String detail) {
        return write(exchange, code, title, detail, Map.of());
    }

    /**
     * Writes the problem of {@code code} with its default status and params.
     *
     * @param exchange current exchange; its response is written
     * @param code     error code; also gives the type and the status
     * @param title    short human-readable title of the error class
     * @param detail   specific explanation for this occurrence
     * @param params   named values for the frontend message, camelCase keys,
     *                 never internal data; {@code null} is the same as empty.
     *                 The key {@code retryAfterSeconds} is reserved: it is set
     *                 from the Retry-After and overrides a caller key of that name
     * @return Mono completing when the response is fully written
     */
    public Mono<Void> write(ServerWebExchange exchange, GatewayErrorCode code,
                            String title, String detail, Map<String, Object> params) {
        return render(exchange, clock, new Problem(code.status(), code.type(), code,
                title, detail, paramsOrEmpty(params), null));
    }

    /**
     * Writes the problem of {@code code} with an explicit status, for the
     * codes that cover several statuses (GATEWAY_REQUEST_REJECTED).
     *
     * @param exchange current exchange; its response is written
     * @param code     error code; also gives the type
     * @param status   HTTP status to return instead of the code's default
     * @param title    short human-readable title of the error class
     * @param detail   specific explanation for this occurrence
     * @return Mono completing when the response is fully written
     */
    public Mono<Void> withStatus(ServerWebExchange exchange, GatewayErrorCode code,
                                 HttpStatusCode status, String title, String detail) {
        return render(exchange, clock, new Problem(status, code.type(), code,
                title, detail, Map.of(), null));
    }

    /**
     * Writes the problem of {@code code} with a {@code Retry-After} header
     * and the same seconds in {@code params.retryAfterSeconds}. The wait is
     * rounded up to whole seconds, with a minimum of one.
     *
     * @param exchange   current exchange; its response is written
     * @param code       error code; also gives the type and the status
     * @param title      short human-readable title of the error class
     * @param detail     specific explanation for this occurrence
     * @param retryAfter duration advertised to the client
     * @return Mono completing when the response is fully written
     */
    public Mono<Void> withRetryAfter(ServerWebExchange exchange, GatewayErrorCode code,
                                     String title, String detail, Duration retryAfter) {
        return withRetryAfter(exchange, code, title, detail, Map.of(), retryAfter);
    }

    /**
     * Same as {@link #withRetryAfter(ServerWebExchange, GatewayErrorCode, String, String, Duration)}
     * with named params in the body.
     *
     * @param exchange   current exchange; its response is written
     * @param code       error code; also gives the type and the status
     * @param title      short human-readable title of the error class
     * @param detail     specific explanation for this occurrence
     * @param params     named values for the frontend message, camelCase keys
     * @param retryAfter duration advertised to the client
     * @return Mono completing when the response is fully written
     */
    public Mono<Void> withRetryAfter(ServerWebExchange exchange, GatewayErrorCode code,
                                     String title, String detail, Map<String, Object> params,
                                     Duration retryAfter) {
        return render(exchange, clock, new Problem(code.status(), code.type(), code,
                title, detail, paramsOrEmpty(params), retryAfter));
    }

    /**
     * Returns the params to write, treating {@code null} as empty.
     *
     * @param params named values for the frontend message, or {@code null}
     * @return the same map, or an empty one when {@code null}
     */
    private static Map<String, Object> paramsOrEmpty(Map<String, Object> params) {
        return params == null ? Map.of() : params;
    }

    /**
     * Writes one problem response; shared by this writer and the deprecated
     * static {@link ProblemDetails} adapter, so both bodies are identical.
     *
     * @param exchange current exchange; its response is written
     * @param timeSource clock for the {@code timestamp} member
     * @param problem  what to write
     * @return Mono completing when the response is fully written
     */
    static Mono<Void> render(ServerWebExchange exchange, Clock timeSource, Problem problem) {
        ServerHttpResponse res = exchange.getResponse();

        // If the response is already committed, someone upstream already
        // answered. Insisting throws UnsupportedOperationException when
        // touching headers that are now read-only, and that error hides in the
        // log the one that DOES matter: the one explaining why the request was
        // rejected.
        if (res.isCommitted()) {
            return Mono.empty();
        }

        res.setStatusCode(problem.status());
        res.getHeaders().setContentType(MediaType.APPLICATION_PROBLEM_JSON);
        Map<String, Object> params = new LinkedHashMap<>(problem.params());
        if (problem.retryAfter() != null) {
            long seconds = retrySeconds(problem.retryAfter());
            res.getHeaders().add(HttpHeaders.RETRY_AFTER, String.valueOf(seconds));
            params.put(PARAM_RETRY_AFTER_SECONDS, seconds);
        }

        try {
            byte[] json = MAPPER.writeValueAsBytes(body(exchange, timeSource, problem, params));
            DataBuffer buffer = res.bufferFactory().wrap(json);
            return res.writeWith(Mono.just(buffer));
        } catch (Exception e) {
            // If the error cannot even be serialized, close with the status
            // already set: propagating an exception from error handling would
            // be worse, and would return an opaque 500.
            return res.setComplete();
        }
    }

    /**
     * Whole seconds to advertise: rounded up, never below one. Truncating a
     * 400 ms wait to 0 would tell the client to retry immediately.
     *
     * @param retryAfter the wait to advertise
     * @return the seconds of the header and of {@code params.retryAfterSeconds}
     */
    private static long retrySeconds(Duration retryAfter) {
        long seconds = retryAfter.getSeconds() + (retryAfter.getNano() > 0 ? 1 : 0);
        return Math.max(1, seconds);
    }

    private static Map<String, Object> body(ServerWebExchange exchange, Clock timeSource,
                                            Problem problem, Map<String, Object> params) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", problem.type().toString());
        body.put("title", problem.title());
        body.put("status", problem.status().value());
        body.put("detail", problem.detail());
        body.put("instance", resolveInstance(exchange));

        String requestId = exchange.getRequest().getHeaders().getFirst(IdentityHeaders.REQUEST_ID);
        if (requestId != null) {
            body.put("request_id", requestId);
        }
        body.put("code", problem.code().name());
        body.put("params", params);
        body.put("errors", List.of());
        body.put("timestamp", Instant.now(timeSource).truncatedTo(ChronoUnit.SECONDS).toString());

        // Extra keys put by whoever cuts the request. AccountStateGuard adds
        // `account_status`, kept at the root for the clients that read it
        // there before `params` existed. The contract keys above always win,
        // and the attribute is consumed so it applies to this response only.
        Object extras = exchange.getAttributes().remove(ATTR_EXTRAS);
        if (extras instanceof Map<?, ?> m) {
            m.forEach((k, v) -> body.putIfAbsent(String.valueOf(k), v));
        }
        return body;
    }

    /**
     * Returns the path the client originally requested, not the one the
     * Gateway is currently serving: after a breaker forward to
     * {@code /fallback/servicio} it still points at the called path.
     *
     * @param exchange current exchange; provides the original URL
     * @return the original request path, falling back to the current path
     */
    private static String resolveInstance(ServerWebExchange exchange) {
        Object original = exchange.getAttribute(
                ServerWebExchangeUtils.GATEWAY_ORIGINAL_REQUEST_URL_ATTR);
        if (original instanceof Collection<?> urls) {
            for (Object u : urls) {
                if (u instanceof URI uri && uri.getRawPath() != null) {
                    return uri.getRawPath();
                }
            }
        }
        return exchange.getRequest().getPath().value();
    }

    /**
     * One problem response to write.
     *
     * @param status     HTTP status of the response
     * @param type       problem type URI; never changes for a situation
     * @param code       stable error code sent in {@code code}
     * @param title      short human-readable title
     * @param detail     specific explanation for this occurrence
     * @param params     named values for the message; {@code {}} when none
     * @param retryAfter Retry-After to advertise, or {@code null}
     */
    record Problem(HttpStatusCode status, URI type, GatewayErrorCode code, String title,
                   String detail, Map<String, Object> params, Duration retryAfter) {
    }
}
