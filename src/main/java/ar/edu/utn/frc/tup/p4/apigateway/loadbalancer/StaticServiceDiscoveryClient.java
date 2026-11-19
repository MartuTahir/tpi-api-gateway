package ar.edu.utn.frc.tup.p4.apigateway.loadbalancer;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.StaticServiceProperties;
import org.springframework.cloud.client.DefaultServiceInstance;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.discovery.ReactiveDiscoveryClient;
import reactor.core.publisher.Flux;

import java.net.URI;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Discovery client that answers with a fixed instance for the services that
 * have a static URL and delegates everything else to the real (Eureka) client.
 * For a static service the discovery registry is never consulted, so nothing
 * registered there under the same serviceId can receive its traffic.
 */
public final class StaticServiceDiscoveryClient implements ReactiveDiscoveryClient {

    /** Default port of an http URL without one. */
    private static final int HTTP_PORT = 80;
    /** Default port of an https URL without one. */
    private static final int HTTPS_PORT = 443;

    /** The registry-backed client used for every other service. */
    private final ReactiveDiscoveryClient delegate;
    /** Fixed instance per lower-case serviceId. */
    private final Map<String, ServiceInstance> fixed;

    /**
     * Creates the overriding client.
     *
     * @param registryClient the discovery client for services without a static URL
     * @param properties static destinations, already validated
     */
    public StaticServiceDiscoveryClient(ReactiveDiscoveryClient registryClient, StaticServiceProperties properties) {
        this.delegate = registryClient;
        Map<String, ServiceInstance> byId = new HashMap<>();
        properties.urls().forEach((serviceId, url) -> byId.put(serviceId, instance(serviceId, URI.create(url))));
        this.fixed = Map.copyOf(byId);
    }

    private static ServiceInstance instance(String serviceId, URI uri) {
        boolean secure = "https".equalsIgnoreCase(uri.getScheme());
        int port = uri.getPort() >= 0 ? uri.getPort() : secure ? HTTPS_PORT : HTTP_PORT;
        return new DefaultServiceInstance(serviceId + "-static", serviceId, uri.getHost(), port, secure);
    }

    @Override
    public String description() {
        return "static(" + String.join(",", fixed.keySet()) + ") over " + delegate.description();
    }

    @Override
    public Flux<ServiceInstance> getInstances(String serviceId) {
        ServiceInstance instance = serviceId == null ? null : fixed.get(serviceId.toLowerCase(Locale.ROOT));
        return instance == null ? delegate.getInstances(serviceId) : Flux.just(instance);
    }

    @Override
    public Flux<String> getServices() {
        return Flux.concat(delegate.getServices(), Flux.fromIterable(fixed.keySet())).distinct();
    }

    @Override
    public int getOrder() {
        return delegate.getOrder();
    }
}
