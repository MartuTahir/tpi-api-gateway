package ar.edu.utn.frc.tup.p4.apigateway.filters;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.AssessmentTransportProperties;
import ar.edu.utn.frc.tup.p4.apigateway.constants.ErrorTypes;
import ar.edu.utn.frc.tup.p4.apigateway.routing.AssessmentTransportRoutes;
import ar.edu.utn.frc.tup.p4.apigateway.web.ProblemDetails;
import io.netty.channel.ConnectTimeoutException;
import io.netty.handler.timeout.ReadTimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.NotFoundException;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.http.server.reactive.ServerHttpResponseDecorator;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.ResponseStatusException;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.PrematureCloseException;
import reactor.netty.internal.shaded.reactor.pool.PoolAcquireTimeoutException;

import java.net.ConnectException;
import java.net.UnknownHostException;
import java.time.Duration;

/**
 * Applies streaming response idle deadlines, maps upstream failures, and
 * releases permits.
 */
@Component
public final class AssessmentTransportLifecycleFilter implements GlobalFilter, Ordered {

    /** Logger records only route and method, never credentials. */
    private static final Logger LOG = LoggerFactory.getLogger(AssessmentTransportLifecycleFilter.class);

    /**
     * Runs outside NettyWriteResponseFilter so release includes the full
     * response body.
     */
    private static final int FILTER_ORDER = -2;

    /** HTTP status used by gateway-owned transport deadlines. */
    private static final int GATEWAY_TIMEOUT_STATUS = 504;

    /** Problem copy for upstream failures observed before response commitment. */
    private static final String UNAVAILABLE_TITLE = "Service temporarily unavailable";
    /** Safe user-facing explanation for a temporary upstream outage. */
    private static final String UNAVAILABLE_DETAIL = "Try again in a few seconds.";

    /** Configured per-profile deadlines and retry delays. */
    private final AssessmentTransportProperties properties;

    /**
     * Creates the lifecycle filter.
     *
     * @param transportProperties per-profile deadlines and retry delays
     */
    public AssessmentTransportLifecycleFilter(AssessmentTransportProperties transportProperties) {
        this.properties = transportProperties;
    }

    /**
     * Wraps special route responses and releases permits after writes
     * complete.
     *
     * @param exchange current gateway exchange
     * @param chain remaining gateway filter chain
     * @return response completion, problem response, or terminal stream error
     */
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        String profile = profile(exchange);
        if (profile == null) {
            return chain.filter(exchange);
        }

        ServerHttpResponse decoratedResponse = new IdleTimeoutResponse(exchange.getResponse(), idleTimeout(profile));
        ServerWebExchange decoratedExchange = exchange.mutate().response(decoratedResponse).build();
        return chain.filter(decoratedExchange)
                .timeout(maxDuration(profile), Mono.error(new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT,
                        "Assessment transfer total deadline exceeded")))
                .onErrorResume(error -> handleTransportError(decoratedExchange, error))
                .doFinally(signal -> releasePermit(decoratedExchange));
    }

    private Mono<Void> handleTransportError(ServerWebExchange exchange, Throwable error) {
        if (exchange.getResponse().isCommitted()) {
            return Mono.error(error);
        }
        // NettyRoutingFilter reports header deadlines as 504; preserve that mapping.
        // Our idle and total deadlines also use 504, never an upstream-outage 503.
        if (error instanceof ResponseStatusException status && status.getStatusCode().value() == GATEWAY_TIMEOUT_STATUS) {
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
        LOG.warn("ASSESSMENT_UPSTREAM_UNAVAILABLE {} {}", exchange.getRequest().getMethod(),
                exchange.getRequest().getPath().value());
        return ProblemDetails.withRetryAfter(exchange, HttpStatus.SERVICE_UNAVAILABLE,
                ErrorTypes.GATEWAY_UPSTREAM_UNAVAILABLE, UNAVAILABLE_TITLE, UNAVAILABLE_DETAIL,
                properties.unavailableRetryAfter());
    }

    private boolean isUpstreamUnavailable(Throwable error) {
        Throwable current = error;
        while (current != null) {
            if (current instanceof ConnectException || current instanceof UnknownHostException
                    || current instanceof PrematureCloseException || current instanceof ConnectTimeoutException
                    || current instanceof ReadTimeoutException || current instanceof PoolAcquireTimeoutException
                    || current instanceof NotFoundException) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private void releasePermit(ServerWebExchange exchange) {
        Object value = exchange.getAttribute(AssessmentTransportAdmissionFilter.PERMIT_ATTRIBUTE);
        if (value instanceof AssessmentTransportAdmissionFilter.Permit permit) {
            permit.release();
        }
    }

    private String profile(ServerWebExchange exchange) {
        Route route = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
        if (route == null) {
            return null;
        }
        Object profile = route.getMetadata().get(AssessmentTransportRoutes.METADATA_KEY);
        return profile instanceof String value ? value : null;
    }

    private Duration idleTimeout(String profile) {
        return AssessmentTransportRoutes.GIT.equals(profile)
                ? properties.gitResponseIdleTimeout() : properties.sseResponseIdleTimeout();
    }

    private Duration maxDuration(String profile) {
        return AssessmentTransportRoutes.GIT.equals(profile)
                ? properties.gitMaxDuration() : properties.sseMaxDuration();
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

    /**
     * Enforces per-chunk inactivity without joining or copying buffers.
     */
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
            return Flux.error(new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT,
                    "Assessment response idle deadline exceeded"));
        }
    }
}
