package ar.edu.utn.frc.tup.p4.apigateway.config;

import ar.edu.utn.frc.tup.p4.apigateway.filters.CorrelationIdFilter;
import io.micrometer.context.ContextRegistry;
import io.micrometer.context.ThreadLocalAccessor;
import jakarta.annotation.PostConstruct;
import org.slf4j.MDC;
import org.springframework.context.annotation.Configuration;

/**
 * Bridges request identifiers from Reactor's context into the MDC.
 * Registers one {@link ThreadLocalAccessor} for each correlation key so that
 * automatic context propagation restores logging metadata around each signal.
 */
// The ids are published in the Reactor context (right for WebFlux: a request
// hops threads and a ThreadLocal is lost) while logback's %X reads the MDC,
// which is a ThreadLocal. Both ends were right and the middle did not exist,
// so every log line came out as `[api-gateway,,,]`: the ids were generated,
// travelled downstream and came back, just not into the log. The same ids the
// microservices log have to appear here for the trail to close (DoD #9).
@Configuration
public class CorrelationMdcConfig {

    /**
     * Registers the MDC bridge after construction.
     * Subclasses that override this method must register all three correlation
     * keys and preserve the idempotent registration behavior.
     */
    @PostConstruct
    void registerBridge() {
        // Idempotent: registering the same key twice replaces, does not
        // duplicate. It matters because Spring's context is cached across test
        // classes.
        //
        // No need to call Hooks.enableAutomaticContextPropagation(): Boot does
        // it for `spring.reactor.context-propagation: auto`.
        // The accessor's key must be EXACTLY the Reactor context key, or
        // nothing is restored and the symptom is the same as having no bridge
        // at all — hence the constant and not a literal.
        ContextRegistry.getInstance().registerThreadLocalAccessor(
                new MdcKeyAccessor(CorrelationIdFilter.CTX_REQUEST_ID));
        ContextRegistry.getInstance().registerThreadLocalAccessor(
                new MdcKeyAccessor(CorrelationIdFilter.CTX_TRACE_ID));
        ContextRegistry.getInstance().registerThreadLocalAccessor(
                new MdcKeyAccessor(CorrelationIdFilter.CTX_SPAN_ID));
    }

    /** Provides MDC access for one Reactor context key. */
    static final class MdcKeyAccessor implements ThreadLocalAccessor<String> {

        /** The Reactor context key mirrored in the MDC. */
        private final String mdcKey;

        MdcKeyAccessor(String contextKey) {
            this.mdcKey = contextKey;
        }

        @Override
        public Object key() {
            return mdcKey;
        }

        @Override
        public String getValue() {
            return MDC.get(mdcKey);
        }

        @Override
        public void setValue(String value) {
            MDC.put(mdcKey, value);
        }

        /** Leaving the scope: clean, or the id leaks into the next request. */
        @Override
        public void setValue() {
            MDC.remove(mdcKey);
        }
    }
}
