package ar.edu.utn.frc.tup.p4.apigateway.web;

/**
 * Bean ordering constants for {@code @Order} annotations in the {@code web}
 * package. Living in a separate type lets us reference these values from
 * annotations, where a {@code private static final} field of the target class
 * would create a forward reference.
 */
final class GatewayOrders {

    /** Must run ahead of {@code DefaultErrorWebExceptionHandler} (which is at -1). */
    static final int ERROR_HANDLER = -2;

    private GatewayOrders() {
    }
}
