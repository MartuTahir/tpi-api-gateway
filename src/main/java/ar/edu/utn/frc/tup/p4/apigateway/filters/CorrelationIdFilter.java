package ar.edu.utn.frc.tup.p4.apigateway.filters;

import ar.edu.utn.frc.tup.p4.apigateway.constants.IdentityHeaders;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.util.context.Context;

import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.UUID;

/**
 * Pipeline step 2 - {@code @Order(10)}. Accepts an incoming {@code traceparent}
 * instead of overwriting it, and publishes the request, trace and span ids
 * into the Reactor context so {@code CorrelationMdcConfig} can bridge them
 * into MDC. Both incoming ids are untrusted input: anything that does not
 * match the expected shape is discarded and regenerated.
 */
@Component
// A stateless filter: there is nothing to initialise, so PMD asking for an
// explicit constructor cannot be satisfied — an empty one trips
// UnnecessaryConstructor instead.
@SuppressWarnings("PMD.AtLeastOneConstructor")
public class CorrelationIdFilter implements GlobalFilter, Ordered {

    // An INCOMING traceparent is accepted (W3C Trace Context): if another
    // service started the trace, overwriting it splits the trail in two right
    // at the edge. That is why traceparent is NOT in remove-request-headers in
    // application.yml, unlike the five identity headers.
    //
    // The context propagates through the Reactor context, not MDC/ThreadLocal:
    // in WebFlux a request hops between threads and a ThreadLocal is lost.
    //
    // The traceId and spanId derive from the traceparent - the same value
    // travels downstream and is what the microservices put in their logs
    // (RequestLogFilter in users-service). This filter publishes all three ids
    // into the Reactor context; CorrelationMdcConfig turns them into MDC
    // around each signal, so the logback pattern prints them in the gateway's
    // own line.
    //
    // Both incoming ids are UNTRUSTED input: they go into the response
    // headers, the MDC (logs) and downstream. Anything that is not shaped
    // like an id is discarded and regenerated. A zero trace or span id is
    // invalid W3C context even though its hex shape is otherwise valid.

    /** Position of this filter in the gateway pipeline. */
    public static final int ORDER = 10;

    /** Position of the trace id in {@code version-traceId-spanId-flags}. */
    private static final int TRACE_ID_INDEX = 1;

    /** Length of the trace id, in hex characters. */
    private static final int TRACE_ID_HEX_LENGTH = 32;

    /** Position of the span id in {@code version-traceId-spanId-flags}. */
    private static final int SPAN_ID_INDEX = 2;

    /** Length of the span id, in hex characters. */
    private static final int SPAN_ID_HEX_LENGTH = 16;

    /** Version, trace id and span id must be present. */
    private static final int MIN_TRACEPARENT_PARTS = 3;

    /** Reactor context key for the request id. */
    public static final String CTX_REQUEST_ID = "requestId";

    /** Reactor context key for the trace id. */
    public static final String CTX_TRACE_ID = "traceId";

    /** Reactor context key for the span id. */
    public static final String CTX_SPAN_ID = "spanId";

    /** Source of randomness for generated trace and span ids. */
    private static final SecureRandom RANDOM = new SecureRandom();

    /**
     * What an incoming {@code X-Request-Id} may look like. Letters, digits and
     * {@code . _ : -}, up to 128 chars: enough for any UUID/trace id, useless
     * for a log-injection payload (no whitespace, no quotes, no newlines).
     */
    private static final java.util.regex.Pattern REQUEST_ID_PATTERN =
            java.util.regex.Pattern.compile("[A-Za-z0-9._:-]{1,128}");

    /** Strict W3C Trace Context: version 00, lowercase hex, flags 00/01. */
    private static final java.util.regex.Pattern TRACEPARENT_PATTERN =
            java.util.regex.Pattern.compile("00-[0-9a-f]{32}-[0-9a-f]{16}-0[01]");

    /**
     * Accepts or regenerates the request id and {@code traceparent}, and
     * publishes both plus the derived trace/span ids into the Reactor context.
     *
     * @param exchange the current server exchange
     * @param chain the rest of the filter chain
     * @return the completion of the request handling
     */
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        String requestId = validOrGenerated(
                exchange.getRequest().getHeaders().getFirst(IdentityHeaders.REQUEST_ID),
                REQUEST_ID_PATTERN, () -> UUID.randomUUID().toString());
        String incomingTraceparent = exchange.getRequest().getHeaders().getFirst("traceparent");
        String traceparent = validTraceparent(incomingTraceparent)
                ? incomingTraceparent : newTraceparent();

        ServerWebExchange mutated = exchange.mutate()
                .request(r -> r.header(IdentityHeaders.REQUEST_ID, requestId)
                               .header("traceparent", traceparent))
                .build();

        // Send it back in the response: it is the id a user can report.
        mutated.getResponse().getHeaders().set(IdentityHeaders.REQUEST_ID, requestId);

        return chain.filter(mutated)
                .contextWrite(Context.of(
                        CTX_REQUEST_ID, requestId,
                        CTX_TRACE_ID, traceparentTraceId(traceparent),
                        CTX_SPAN_ID, traceparentSpanId(traceparent)));
    }

    /**
     * W3C Trace Context: {@code 00-{traceId 32 hex}-{spanId 16 hex}-{flags}}.
     *
     * @param traceparent the raw {@code traceparent} header value
     * @return the trace id, or an empty string when it cannot be extracted
     */
    private static String traceparentTraceId(String traceparent) {
        return part(traceparent, TRACE_ID_INDEX, TRACE_ID_HEX_LENGTH);
    }

    private static String traceparentSpanId(String traceparent) {
        return part(traceparent, SPAN_ID_INDEX, SPAN_ID_HEX_LENGTH);
    }

    private static String part(String traceparent, int index, int length) {
        if (traceparent == null) {
            return "";
        }
        String[] parts = traceparent.split("-");
        if (parts.length < MIN_TRACEPARENT_PARTS) {
            return "";
        }
        String p = parts[index];
        if (p.length() != length || !p.matches("[0-9a-fA-F]{" + length + "}")) {
            return "";
        }
        return p;
    }

    private static String newTraceparent() {
        byte[] trace = new byte[TRACE_ID_HEX_LENGTH / 2];
        byte[] span = new byte[SPAN_ID_HEX_LENGTH / 2];
        do {
            RANDOM.nextBytes(trace);
        } while (allZero(trace));
        do {
            RANDOM.nextBytes(span);
        } while (allZero(span));
        HexFormat hex = HexFormat.of();
        return "00-" + hex.formatHex(trace) + "-" + hex.formatHex(span) + "-01";
    }

    private static boolean allZero(byte[] value) {
        for (byte b : value) {
            if (b != 0) {
                return false;
            }
        }
        return true;
    }

    private String validOrGenerated(String incoming, java.util.regex.Pattern pattern,
                                        java.util.function.Supplier<String> generator) {
        if (incoming == null || incoming.isBlank()) {
            return generator.get();
        }
        // Malformed or hostile: regenerate. The value is NOT logged as-is —
        // it would be the injection itself — only its shape is worth knowing.
        if (!pattern.matcher(incoming).matches()) {
            return generator.get();
        }
        return incoming;
    }

    private static boolean validTraceparent(String incoming) {
        if (incoming == null || !TRACEPARENT_PATTERN.matcher(incoming).matches()) {
            return false;
        }
        String[] parts = incoming.split("-");
        return !parts[TRACE_ID_INDEX].chars().allMatch(c -> c == '0')
                && !parts[SPAN_ID_INDEX].chars().allMatch(c -> c == '0');
    }

    /**
     * @return {@value #ORDER}, this filter's position in the gateway pipeline
     */
    @Override
    public int getOrder() {
        return ORDER;
    }
}
