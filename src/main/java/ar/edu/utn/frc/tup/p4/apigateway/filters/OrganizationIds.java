package ar.edu.utn.frc.tup.p4.apigateway.filters;

import java.util.Locale;
import java.util.UUID;

/** Shared definition of a valid organization id. */
public final class OrganizationIds {

    private OrganizationIds() {
    }

    /**
     * Normalizes an organization id.
     *
     * @param value claim or parameter value
     * @return lowercase 8-4-4-4-12 form, or null when invalid
     */
    public static String canonical(Object value) {
        if (!(value instanceof String text) || !text.equals(text.trim())) {
            return null;
        }
        try {
            String canonical = UUID.fromString(text).toString();
            return canonical.equalsIgnoreCase(text) ? canonical.toLowerCase(Locale.ROOT) : null;
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }
}
