package ar.edu.utn.frc.tup.p4.apigateway.loadbalancer;

import java.util.List;
import java.util.regex.Pattern;

/**
 * The single grammar of the {@code X-Tpi-Variant} header: one to five hints
 * separated by a bare comma, each hint made of lower-case letters and digits
 * with inner hyphens, one to 24 characters. The platform edge nginx enforces
 * the same grammar; the gateway repeats it because its port is also reachable
 * without passing through nginx.
 */
public final class VariantGrammar {

    /** One hint: lower-case alphanumerics with inner hyphens, 1 to 24 characters. */
    static final String HINT = "[a-z0-9](?:[a-z0-9-]{0,22}[a-z0-9])?";

    /** A whole header line: one to five hints, bare commas, no spaces. */
    public static final String LIST_PATTERN = "^" + HINT + "(?:," + HINT + "){0,4}$";

    /** Compiled form of {@link #LIST_PATTERN}. */
    private static final Pattern LIST = Pattern.compile(LIST_PATTERN);

    /** Compiled form of a single hint. */
    private static final Pattern SINGLE = Pattern.compile("^" + HINT + "$");

    private VariantGrammar() {
    }

    /**
     * Tells whether a whole header line follows the grammar.
     *
     * @param value raw header line, may be {@code null}
     * @return {@code true} when it is a valid list of one to five hints
     */
    public static boolean isValidList(String value) {
        return value != null && LIST.matcher(value).matches();
    }

    /**
     * Tells whether one hint follows the grammar.
     *
     * @param hint a single hint, may be {@code null}
     * @return {@code true} when it is a valid hint
     */
    public static boolean isValidHint(String hint) {
        return hint != null && SINGLE.matcher(hint).matches();
    }

    /**
     * Splits one header line into its hints.
     *
     * @param value raw header line, may be {@code null}
     * @return the hints in order, or an empty list when the line is invalid
     */
    public static List<String> parse(String value) {
        return isValidList(value) ? List.of(value.split(",")) : List.of();
    }

}
