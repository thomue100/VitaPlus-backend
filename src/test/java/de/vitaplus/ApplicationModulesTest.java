package de.vitaplus;

import org.junit.jupiter.api.Test;
import org.springframework.modulith.core.ApplicationModules;
import org.springframework.modulith.docs.Documenter;

/**
 * Architektur der fachlichen Module (Spring Modulith). Als Modul zählen nur Pakete mit {@code package-info.java} und
 * {@code @ApplicationModule} (spring.modulith.detection-strategy=explicitly-annotated). Braucht weder Spring-Kontext
 * noch Datenbank: Modulith liest nur die übersetzten Klassen.
 *
 * <p>Regeln: keine Kreise zwischen Modulen; andere Module nutzen nur das Hauptpaket eines Moduls, nie {@code .internal}.
 * Das offene Modul {@code gemeinsam} dürfen alle vollständig nutzen.
 */
class ApplicationModulesTest {

    static final ApplicationModules MODULE = ApplicationModules.of(VitaPlusBackendApplication.class);

    /** Schlägt fehl, sobald eine Modulgrenze verletzt wird; die Meldung nennt Klasse und Zeile. */
    @Test
    void modulgrenzenEingehalten() {
        MODULE.verify();
    }

    /** Erkannte Module ausgeben und Diagramme nach target/spring-modulith-docs schreiben (Übersicht, je Modul ein Bild) */
    @Test
    void dokumentieren() {
        System.out.println(MODULE);
        new Documenter(MODULE).writeDocumentation();
    }
}
