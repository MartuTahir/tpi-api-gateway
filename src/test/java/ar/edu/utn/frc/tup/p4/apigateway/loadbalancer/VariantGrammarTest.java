package ar.edu.utn.frc.tup.p4.apigateway.loadbalancer;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Unit tests for the single grammar of the {@code X-Tpi-Variant} header.
 */
class VariantGrammarTest {

    @ParameterizedTest
    @ValueSource(strings = {"ramiro", "a", "0", "ramiro,martina", "a,b,c,d,e", "a-b", "ab1-c2",
            "aaaaaaaaaaaaaaaaaaaaaaaa"})
    void accepts_valid_lists(String value) {
        assertThat(VariantGrammar.isValidList(value)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "Ramiro", "ramiro, qa", " ramiro", "ramiro ", "-a", "a-", "a,,b", ",", "-",
            "a,b,c,d,e,f", "aaaaaaaaaaaaaaaaaaaaaaaaa", "a_b", "ramiro;x", "ramiro\n", "a,", ",a"})
    void rejects_invalid_lists(String value) {
        assertThat(VariantGrammar.isValidList(value)).isFalse();
    }

    @Test
    void rejects_null() {
        assertThat(VariantGrammar.isValidList(null)).isFalse();
        assertThat(VariantGrammar.isValidHint(null)).isFalse();
    }

    @Test
    void a_single_hint_cannot_contain_a_comma() {
        assertThat(VariantGrammar.isValidHint("ramiro")).isTrue();
        assertThat(VariantGrammar.isValidHint("ramiro,qa")).isFalse();
        assertThat(VariantGrammar.isValidHint("")).isFalse();
    }

    @Test
    void parse_returns_the_hints_in_order_or_nothing() {
        assertThat(VariantGrammar.parse("ramiro,martina")).containsExactly("ramiro", "martina");
        assertThat(VariantGrammar.parse("ramiro, martina")).isEmpty();
        assertThat(VariantGrammar.parse(null)).isEmpty();
    }
}
