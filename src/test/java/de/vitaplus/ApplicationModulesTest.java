package de.vitaplus;

import org.junit.jupiter.api.Test;
import org.springframework.modulith.core.ApplicationModules;
import org.springframework.modulith.docs.Documenter;

/**
 * Architektur der fachlichen Module (Spring Modulith). Als Modul zählen nur Pakete mit {@code package-info.java} und
 * {@code @ApplicationModule} (spring.modulith.detection-strategy=explicitly-annotated). Braucht weder Spring-Kontext
 * noch Datenbank: Modulith liest nur die übersetzten Klassen.
 */
class ApplicationModulesTest {

    static final ApplicationModules MODULE = ApplicationModules.of(VitaPlusBackendApplication.class);

    /** Erkannte Module ausgeben und Diagramme nach target/spring-modulith-docs schreiben (Übersicht, je Modul ein Bild) */
    @Test
    void dokumentieren() {
        System.out.println(MODULE);
        new Documenter(MODULE).writeDocumentation();
    }

    /** Übergangsweise: Verstöße nur ausgeben, bis die Module entflochten sind */
    @Test
    void verstoesseAnzeigen() {
        var v = MODULE.detectViolations();
        System.out.println("VERSTOESSE " + v.getMessages().size());
        v.getMessages().forEach(m -> System.out.println("VERSTOSS " + m.replace('\n', ' ')));
    }
}
