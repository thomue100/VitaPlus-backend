package de.vitaplus;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import de.vitaplus.gemeinsam.JsWerte;

class JsWerteTest {

    @Test
    @DisplayName("Beträge und Zahlen deutsch formatiert, auch ohne Locale-Daten im Native Image")
    void deutscheZahlen() {
        assertThat(JsWerte.euro(591)).isEqualTo("591,00 €");
        assertThat(JsWerte.euro(7012.5)).isEqualTo("7.012,50 €");
        assertThat(JsWerte.euro(1234567.891)).isEqualTo("1.234.567,89 €");
        assertThat(JsWerte.euro(-12.5)).isEqualTo("-12,50 €");
        assertThat(JsWerte.euro(0.125)).isEqualTo("0,12 €");
        assertThat(JsWerte.deutsch(1234.5)).isEqualTo("1.234,5");
        assertThat(JsWerte.deutsch(84150)).isEqualTo("84.150");
        assertThat(JsWerte.deutsch(2.4999)).isEqualTo("2,5");
        assertThat(JsWerte.deutsch(0.1234)).isEqualTo("0,123");
    }
}
