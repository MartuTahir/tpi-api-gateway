package ar.edu.utn.frc.tup.p4.apigateway.loadbalancer;

import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.loadbalancer.Request;
import org.springframework.cloud.client.loadbalancer.RequestData;
import org.springframework.cloud.client.loadbalancer.RequestDataContext;
import org.springframework.cloud.loadbalancer.core.DelegatingServiceInstanceListSupplier;
import org.springframework.cloud.loadbalancer.core.ServiceInstanceListSupplier;
import org.springframework.http.HttpHeaders;

import reactor.core.publisher.Flux;

/**
 * Selects the candidate instances of a service from the {@code X-Tpi-Variant}
 * header. Wired only when {@code gateway.variants.enabled=true}; with the flag
 * off the stock supplier chain and the stock round-robin run unchanged.
 *
 * <p>
 * The rules implemented here:
 * <ol>
 * <li>Hints are evaluated in the order they appear; the first hint matching at
 * least one registered instance wins and only the instances carrying it are
 * returned.</li>
 * <li>When no hint matches, only instances without any hint (the stable ones)
 * are returned.</li>
 * <li>Without the header, only instances without any hint are returned: a
 * variant never receives traffic from a request that carries no hint.</li>
 * <li>An instance may declare several comma-separated hints in its {@code hint}
 * metadata and matches when any of them is present in the request list.</li>
 * <li>When a service only has hinted instances and none of them matches, the
 * list returned is empty, so the gateway answers 503 instead of leaking a
 * variant.</li>
 * </ol>
 *
 * <p>
 * Round-robin selection among the returned candidates is still done by the stock
 * {@code RoundRobinLoadBalancer} that consumes this supplier.
 */
// The javadoc lists the six selection rules: trimming it to six lines would
// drop the contract this class exists to implement.
@SuppressWarnings("PMD.CommentSize")
public class VariantServiceInstanceListSupplier extends DelegatingServiceInstanceListSupplier {

    /** Header that carries the requested hints. */
    public static final String VARIANT_HEADER = "X-Tpi-Variant";

    /** Instance metadata key that declares the hints of an instance. */
    private static final String HINT_METADATA_KEY = "hint";

    /** Logger of the ignored-hint warnings. */
    private static final Logger LOG = LoggerFactory.getLogger(VariantServiceInstanceListSupplier.class);

    /** Hints allowed to select an instance. */
    private final Set<String> allowedHints;

    /** Instances already reported as ignored, so the warning is logged once. */
    private final Set<String> reportedIgnored = ConcurrentHashMap.newKeySet();

    /**
     * Creates the supplier on top of the stock discovery chain.
     *
     * @param delegate stock supplier that resolves the full instance list
     * @param hints hints allowed to select an instance; an empty collection allows no variant
     */
    public VariantServiceInstanceListSupplier(ServiceInstanceListSupplier delegate,
                                              Collection<String> hints) {
        super(delegate);
        this.allowedHints = Set.copyOf(hints);
    }

    /**
     * Returns the stable instances for callers that do not carry a request.
     *
     * @return the delegation result filtered down to instances without hints
     */
    @Override
    public Flux<List<ServiceInstance>> get() {
        return delegate.get().map(this::stableInstances);
    }

    /**
     * Returns the candidates for this request according to the rules above.
     *
     * @param request request context carrying the headers
     * @return the candidate instances for the request
     */
    @Override
    @SuppressWarnings("rawtypes")
    public Flux<List<ServiceInstance>> get(Request request) {
        List<String> requestedHints = requestedHints(request);
        return delegate.get(request).map(instances -> select(instances, requestedHints));
    }

    /**
     * Applies the ordered first-match rule over the requested hints.
     *
     * @param instances all instances registered for the service
     * @param requestedHints hints from the header, in order
     * @return the matching instances, or the stable ones when nothing matches
     */
    private List<ServiceInstance> select(List<ServiceInstance> instances, List<String> requestedHints) {
        reportIgnored(instances);
        for (String hint : requestedHints) {
            if (!allowedHints.contains(hint)) {
                continue;
            }
            List<ServiceInstance> matches = instances.stream()
                    .filter(instance -> declaredHints(instance).contains(hint))
                    .toList();
            if (!matches.isEmpty()) {
                return matches;
            }
        }
        return stableInstances(instances);
    }

    /**
     * Logs once every instance that declares hints but none of them is allowed.
     *
     * @param instances all instances registered for the service
     */
    private void reportIgnored(List<ServiceInstance> instances) {
        for (ServiceInstance instance : instances) {
            List<String> declared = declaredHints(instance);
            if (!declared.isEmpty() && declared.stream().noneMatch(allowedHints::contains)
                    && reportedIgnored.add(instance.getInstanceId() + "=" + declared)) {
                LOG.warn("VARIANT_HINT_NOT_ALLOWED service={} instance={} hints={}",
                        instance.getServiceId(), instance.getInstanceId(), declared);
            }
        }
    }

    /**
     * Filters out every instance that declares at least one hint.
     *
     * @param instances all instances registered for the service
     * @return the instances without hints
     */
    private List<ServiceInstance> stableInstances(List<ServiceInstance> instances) {
        return instances.stream().filter(instance -> declaredHints(instance).isEmpty()).toList();
    }

    /**
     * Reads the {@code hint} metadata of one instance as a list.
     *
     * @param instance instance to inspect
     * @return the declared hints, empty when the instance has none
     */
    private List<String> declaredHints(ServiceInstance instance) {
        Map<String, String> metadata = instance.getMetadata();
        if (metadata == null || metadata.isEmpty()) {
            return List.of();
        }
        String raw = metadata.get(HINT_METADATA_KEY);
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        List<String> tokens = splitCsv(raw);
        return tokens.isEmpty() ? List.of(raw) : tokens;
    }

    /**
     * Extracts the requested hints from the {@code X-Tpi-Variant} header.
     *
     * @param request request context carrying the headers
     * @return the grammar-validated hints in order, or an empty list when the header is
     *         absent, repeated, or invalid
     */
    @SuppressWarnings("rawtypes")
    private List<String> requestedHints(Request request) {
        RequestData requestData = clientRequest(request);
        if (requestData == null) {
            return List.of();
        }
        HttpHeaders headers = requestData.getHeaders();
        if (headers == null) {
            return List.of();
        }
        List<String> values = headers.get(VARIANT_HEADER);
        if (values == null || values.size() != 1) {
            return List.of();
        }
        return VariantGrammar.parse(values.get(0));
    }

    /**
     * Returns the request payload when the context carries one.
     *
     * @param request request context
     * @return the client request data, or {@code null} when absent
     */
    @SuppressWarnings("rawtypes")
    private RequestData clientRequest(Request request) {
        if (request != null && request.getContext() instanceof RequestDataContext context) {
            return context.getClientRequest();
        }
        return null;
    }

    /**
     * Splits and trims a comma-separated list, dropping empty tokens.
     *
     * @param value raw value
     * @return the non-empty tokens
     */
    private List<String> splitCsv(String value) {
        return Arrays.stream(value.split(",")).map(String::trim).filter(hint -> !hint.isEmpty()).toList();
    }

}
