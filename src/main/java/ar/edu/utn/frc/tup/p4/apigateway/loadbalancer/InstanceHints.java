package ar.edu.utn.frc.tup.p4.apigateway.loadbalancer;

import org.springframework.cloud.client.ServiceInstance;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Reads the {@code hint} metadata an instance registers in discovery.
 * The supplier and the lane predicate share it, so both agree.
 */
public final class InstanceHints {

    /** Instance metadata key that declares the hints of an instance. */
    static final String METADATA_KEY = "hint";

    private InstanceHints() {
    }

    /**
     * Reads the declared hints of one instance.
     *
     * @param instance instance to inspect
     * @return the declared hints in order, empty when there are none; a value of only
     *         separators is returned whole, so the instance is never taken as stable
     */
    public static List<String> declared(ServiceInstance instance) {
        Map<String, String> metadata = instance.getMetadata();
        if (metadata == null || metadata.isEmpty()) {
            return List.of();
        }
        String raw = metadata.get(METADATA_KEY);
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        List<String> tokens = Arrays.stream(raw.split(",")).map(String::trim)
                .filter(hint -> !hint.isEmpty()).toList();
        return tokens.isEmpty() ? List.of(raw) : tokens;
    }
}
