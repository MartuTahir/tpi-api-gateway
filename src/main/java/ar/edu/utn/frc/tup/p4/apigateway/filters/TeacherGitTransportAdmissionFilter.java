package ar.edu.utn.frc.tup.p4.apigateway.filters;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.TeacherGitTransportProperties;
import ar.edu.utn.frc.tup.p4.apigateway.constants.GatewayErrorCode;
import ar.edu.utn.frc.tup.p4.apigateway.routing.TeacherGitRoutes;
import ar.edu.utn.frc.tup.p4.apigateway.web.ProblemWriter;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Admits teacher Git transfers through an independent bounded lane. The lane
 * does not require a student assessment or service token and does not share
 * the student permit pool; practical-challenge authenticates the Basic
 * credential on every request.
 */
@Component
public final class TeacherGitTransportAdmissionFilter implements GlobalFilter, Ordered {

    /**
     * Exchange attribute storing the permit released after the response body
     * completes.
     */
    public static final String PERMIT_ATTRIBUTE = "gateway.teacherGitTransportPermit";

    /** Runs before the ordinary bulkhead and after the generic rate limit. */
    private static final int FILTER_ORDER = 88;

    /** RFC 9457 title for a saturated teacher Git lane. */
    private static final String OVERLOADED_TITLE = "Service temporarily busy";

    /** RFC 9457 detail for a saturated teacher Git lane. */
    private static final String OVERLOADED_DETAIL = "Try again in a few seconds.";

    /** Independent teacher Git capacity. */
    private final Semaphore permits;

    /** Configured retry delay on saturation. */
    private final TeacherGitTransportProperties properties;

    /** Writes the saturation rejection. */
    private final ProblemWriter problems;

    /**
     * Creates the independent teacher Git semaphore.
     *
     * @param transportProperties teacher transport capacity and retry delay
     * @param problemWriter writer of the rejection response
     */
    public TeacherGitTransportAdmissionFilter(TeacherGitTransportProperties transportProperties,
                                              ProblemWriter problemWriter) {
        this.properties = transportProperties;
        this.problems = problemWriter;
        this.permits = new Semaphore(transportProperties.gitMaxConcurrent());
    }

    /**
     * Admits an exact teacher Git transfer or returns the saturation problem.
     *
     * @param exchange current gateway exchange
     * @param chain remaining gateway filter chain
     * @return completion of the admitted request or rejection response
     */
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        if (!TeacherGitRoutes.GIT.equals(TeacherGitRoutes.profile(exchange))) {
            return chain.filter(exchange);
        }
        if (!permits.tryAcquire()) {
            return problems.withRetryAfter(exchange, GatewayErrorCode.GATEWAY_SERVICE_OVERLOADED,
                    OVERLOADED_TITLE, OVERLOADED_DETAIL, properties.overloadRetryAfter());
        }
        exchange.getAttributes().put(PERMIT_ATTRIBUTE, new Permit(permits));
        return chain.filter(exchange);
    }

    /**
     * Returns the admission filter position before the ordinary bulkhead.
     *
     * @return global filter order
     */
    @Override
    public int getOrder() {
        return FILTER_ORDER;
    }

    /** Idempotent permit holder so all terminal paths are safe. */
    public static final class Permit {

        /** Semaphore returned exactly once when the response lifecycle ends. */
        private final Semaphore laneSemaphore;

        /** Guards against multiple release calls on terminal paths. */
        private final AtomicBoolean released = new AtomicBoolean();

        /**
         * Creates a permit for one admitted transfer.
         *
         * @param semaphore lane capacity returned when the response completes
         */
        private Permit(Semaphore semaphore) {
            this.laneSemaphore = semaphore;
        }

        /** Releases capacity once. */
        public void release() {
            if (released.compareAndSet(false, true)) {
                laneSemaphore.release();
            }
        }

        /**
         * Tells lifecycle observers whether this permit has been returned.
         *
         * @return whether capacity has already been returned
         */
        public boolean isReleased() {
            return released.get();
        }
    }
}
