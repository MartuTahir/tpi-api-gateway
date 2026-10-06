package ar.edu.utn.frc.tup.p4.apigateway.loadbalancer;

/**
 * Route lanes: the stable lane is the service route that exists today, the
 * variant lane is the extra route generated per service while
 * {@code gateway.variants.enabled=true}. The lane is carried in the route
 * metadata so readers like the bulkhead can separate their keys without
 * knowing how the route was built.
 */
public final class VariantLanes {

    /** Route metadata key that marks a route as the variant lane. */
    public static final String METADATA_KEY = "gateway-variant-lane";

    /** Metadata value written on the variant route. */
    public static final String VARIANT = "variant";

    private VariantLanes() {
    }

}
