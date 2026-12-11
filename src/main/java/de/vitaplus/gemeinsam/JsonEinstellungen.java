package de.vitaplus.gemeinsam;

import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Leere Eigenschaften von Java-Objekten fallen weg (wie {@code undefined} in JavaScript), Werte in Maps bleiben dagegen
 * auch als {@code null} erhalten – das Frontend erwartet dort ausdrücklich {@code null} (z. B. {@code maxAnzahl: null}).
 */
@Configuration
public class JsonEinstellungen {

    @Bean
    @Order(Ordered.LOWEST_PRECEDENCE)
    JsonMapperBuilderCustomizer nullInMapsBehalten() {
        return builder -> builder.changeDefaultPropertyInclusion(i -> i.withContentInclusion(JsonInclude.Include.ALWAYS));
    }
}
