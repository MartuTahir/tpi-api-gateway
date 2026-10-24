package ar.edu.utn.frc.tup.p4.apigateway.filters;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.TeacherGitTransportProperties;
import ar.edu.utn.frc.tup.p4.apigateway.constants.GatewayErrorCode;
import ar.edu.utn.frc.tup.p4.apigateway.routing.TeacherGitRoutes;
import ar.edu.utn.frc.tup.p4.apigateway.web.ProblemWriter;
import io.netty.channel.ConnectTimeoutException;
import io.netty.handler.timeout.ReadTimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.support.NotFoundException;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpRequestDecorator;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.http.server.reactive.ServerHttpResponseDecorator;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.PrematureCloseException;

import java.net.ConnectException;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Applies the bounded teacher local-Git transport lifecycle: a streaming
 * request-body byte limit (including chunked bodies), response idle deadline,
 * total deadline, upstream failure mapping and permit release after the FULL
 * response body finishes.
 */
@Component
public final class TeacherGitTransportLifecycleFilter implements GlobalFilter, Ordered {

    /** Logger records only method and path, never credentials or bodies. */
    private static final Logger LOG = LoggerFactory.getLogger(TeacherGitTransportLifecycleFilter.class);

    /** Runs outside response writing to release after the full body. */
    private static final int FILTER_ORDER = -2;

    /** HTTP status used by gateway-owned transport deadlines. */
    private static final int GATEWAY_TIMEOUT_STATUS = 504;

    /** Problem copy for upstream failures observed before response commitment. */
    private static final String UNAVAILABLE_TITLE = "Service temporarily unavailable";

    /** Safe user-facing explanation for a temporary upstream outage. */
    private static final String UNAVAILABLE_DETAIL = "Try again in a few seconds.";

    /** Problem copy for an oversized request body. */
    private static final String TOO_LARGE_TITLE = "Payload too large";

    /** Safe explanation for an oversized request body. */
    private static final String TOO_LARGE_DETAIL = "The request body exceeds the configured limit.";

    /** Configured per-profile deadlines, limits and retry delays. */
    private final TeacherGitTransportProperties properties;

    /** Writes the gateway-owned problem responses. */
    private final ProblemWriter problems;

    /**
     * Creates the lifecycle filter.
     *
     * @param transportProperties per-profile deadlines, limits and retry delays
     * @param problemWriter writer of the gateway problem responses
     */
    public TeacherGitTransportLifecycleFilter(TeacherGitTransportProperties transportProperties,
                                              ProblemWriter problemWriter) {
        this.properties = transportProperties;
        this.problems = problemWriter;
    }

    /**
     * Wraps a teacher transport response with the bounded lifecycle.
     *
     * @param exchange current gateway exchange
     * @param chain remaining gateway filter chain
     * @return response completion, problem response, or terminal stream error
     */
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        String profile = TeacherGitRoutes.profile(exchange);
        if (profile == null) {
            return chain.filter(exchange);
        }

        long maxRequestBytes = maxRequestBytes(profile);
        if (exchange.getRequest().getHeaders().getContentLength() > maxRequestBytes) {
            return tooLarge(exchange);
        }

        ServerWebExchange decorated = exchange.mutate()
                .request(new BoundedRequest(exchange.getRequest(), maxRequestBytes))
                .response(new IdleTimeoutResponse(exchange.getResponse(), idleTimeout(profile)))
                .build();
        return chain.filter(decorated)
                .timeout(maxDuration(profile), Mono.error(() -> new ResponseStatusException(
                        HttpStatus.GATEWAY_TIMEOUT, "Teacher Git transfer total deadline exceeded")))
                .onErrorResume(error -> handleTransportError(decorated, error))
                .doFinally(signal -> releasePermit(decorated));
    }

    private Mono<Void> handleTransportError(ServerWebExchange exchange, Throwable error) {
        if (exchange.getResponse().isCommitted()) {
            return Mono.error(error);
        }
        if (hasPayloadOverflow(error)) {
            return tooLarge(exchange);
        }
        if (error instanceof ResponseStatusException status
                && status.getStatusCode().value() == GATEWAY_TIMEOUT_STATUS) {
            return Mono.error(error);
        }
        if (!isUpstreamUnavailable(error)) {
            return Mono.error(error);
        }

        exchange.getResponse().getHeaders().remove("Content-Length");
        exchange.getResponse().getHeaders().remove("Content-Type");
        exchange.getResponse().getHeaders().remove("Transfer-Encoding");
        exchange.getResponse().getHeaders().remove("Content-Encoding");
        exchange.getResponse().getHeaders().remove("Retry-After");
        exchange.getAttributes().remove(ServerWebExchangeUtils.CLIENT_RESPONSE_ATTR);
        exchange.getAttributes().remove(ServerWebExchangeUtils.CLIENT_RESPONSE_CONN_ATTR);
        LOG.warn("TEACHER_GIT_UPSTREAM_UNAVAILABLE {} {}", exchange.getRequest().getMethod(),
                exchange.getRequest().getPath().value());
        return problems.withRetryAfter(exchange, GatewayErrorCode.GATEWAY_UPSTREAM_UNAVAILABLE,
                UNAVAILABLE_TITLE, UNAVAILABLE_DETAIL, properties.unavailableRetryAfter());
    }

    private boolean hasPayloadOverflow(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof PayloadTooLargeException) {
                return true;
            }
        }
        return false;
    }

    private Mono<Void> tooLarge(ServerWebExchange exchange) {
        exchange.getResponse().getHeaders().remove("Content-Type");
        exchange.getResponse().getHeaders().remove("Content-Length");
        return problems.withStatus(exchange, GatewayErrorCode.GATEWAY_REQUEST_REJECTED,
                HttpStatus.PAYLOAD_TOO_LARGE, TOO_LARGE_TITLE, TOO_LARGE_DETAIL);
    }

    private boolean isUpstreamUnavailable(Throwable error) {
        Throwable current = error;
        while (current != null) {
            if (current instanceof ConnectException || current instanceof UnknownHostException
                    || current instanceof PrematureCloseException || current instanceof ConnectTimeoutException
                    || current instanceof ReadTimeoutException || isPoolAcquireTimeout(current)
                    || current instanceof NotFoundException) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private static boolean isPoolAcquireTimeout(Throwable error) {
        return "reactor.netty.internal.shaded.reactor.pool.PoolAcquireTimeoutException"
                .equals(error.getClass().getName());
    }

    private void releasePermit(ServerWebExchange exchange) {
        Object value = exchange.getAttribute(TeacherGitTransportAdmissionFilter.PERMIT_ATTRIBUTE);
        if (value instanceof TeacherGitTransportAdmissionFilter.Permit permit) {
            permit.release();
        }
    }

    private long maxRequestBytes(String profile) {
        return !TeacherGitRoutes.GIT.equals(profile)
                ? properties.exchangeMaxRequestBytes() : properties.maxRequestBytes();
    }

    private Duration idleTimeout(String profile) {
        return !TeacherGitRoutes.GIT.equals(profile)
                ? properties.exchangeTimeout() : properties.gitResponseIdleTimeout();
    }

    private Duration maxDuration(String profile) {
        return !TeacherGitRoutes.GIT.equals(profile)
                ? properties.exchangeTimeout() : properties.gitMaxDuration();
    }

    /**
     * Returns the outer lifecycle filter position.
     *
     * @return global filter order
     */
    @Override
    public int getOrder() {
        return FILTER_ORDER;
    }

    /** Enforces the request byte limit without aggregating or copying buffers. */
    private static final class BoundedRequest extends ServerHttpRequestDecorator {

        /** Maximum request bytes. */
        private final long limit;

        private BoundedRequest(ServerHttpRequest delegate, long maxBytes) {
            super(delegate);
            this.limit = maxBytes;
        }

        @Override
        public Flux<DataBuffer> getBody() {
            AtomicLong total = new AtomicLong();
            return super.getBody().map(buffer -> {
                if (total.addAndGet(buffer.readableByteCount()) > limit) {
                    DataBufferUtils.release(buffer);
                    throw new PayloadTooLargeException();
                }
                return buffer;
            });
        }
    }

    /** Enforces per-chunk inactivity without joining or copying buffers. */
    private static final class IdleTimeoutResponse extends ServerHttpResponseDecorator {

        /** Maximum quiet period between response buffers. */
        private final Duration timeout;

        private IdleTimeoutResponse(ServerHttpResponse delegate, Duration idleTimeout) {
            super(delegate);
            this.timeout = idleTimeout;
        }

        @Override
        public Mono<Void> writeWith(Publisher<? extends DataBuffer> body) {
            return super.writeWith(Flux.from(body).timeout(timeout, idleFailure()));
        }

        @Override
        public Mono<Void> writeAndFlushWith(Publisher<? extends Publisher<? extends DataBuffer>> body) {
            Flux<Publisher<? extends DataBuffer>> guarded = Flux.from(body).timeout(timeout, idleFailure())
                    .map(buffers -> Flux.from(buffers).timeout(timeout, idleFailure()));
            return super.writeAndFlushWith(guarded);
        }

        private static <T> Flux<T> idleFailure() {
            return Flux.error(() -> new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT,
                    "Teacher Git response idle deadline exceeded"));
        }
    }

    /** Signals that the streaming request body exceeded its configured bound. */
    private static final class PayloadTooLargeException extends RuntimeException {

        private static final long serialVersionUID = 1L;
    }
}
