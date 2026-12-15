package de.vitaplus.zugang;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Zugangsregeln für Endpunkte; ohne Angabe ist eine gültige Sitzung nötig. */
public final class Zugang {

    private Zugang() {
    }

    /** Ohne Anmeldung erreichbar; eine vorhandene Sitzung wird trotzdem ausgewertet. */
    @Target(ElementType.METHOD)
    @Retention(RetentionPolicy.RUNTIME)
    public @interface Oeffentlich {
    }

    /** Nur für die angegebene Rolle bzw. eine der angegebenen Rollen. */
    @Target(ElementType.METHOD)
    @Retention(RetentionPolicy.RUNTIME)
    public @interface NurRolle {
        String[] value();
    }

    /** Hintergrundabfrage: verlängert die Sitzung nicht. */
    @Target(ElementType.METHOD)
    @Retention(RetentionPolicy.RUNTIME)
    public @interface Hintergrund {
    }

    /** Bei einer (simulierten) Störung nicht verfügbar – Antragsannahme und Uploads. */
    @Target(ElementType.METHOD)
    @Retention(RetentionPolicy.RUNTIME)
    public @interface StoerungBetroffen {
    }

    /** Höchstens {@code anzahl} Anfragen je Client-Adresse in {@code sekunden} (siehe {@link Drosselung}). */
    @Target(ElementType.METHOD)
    @Retention(RetentionPolicy.RUNTIME)
    public @interface Begrenzt {
        int anzahl();

        int sekunden() default 60;
    }

    /**
     * Auch für Mitarbeitende erreichbar, die die Authenticator-App noch nicht eingerichtet haben (alle anderen Endpunkte
     * antworten ihnen mit 403 {@code ZWEI_FAKTOR_EINRICHTEN}). Zugleich die Grundfunktionen des Kontos, die externe Konten des
     * Partnerportals nutzen dürfen; alle übrigen Endpunkte ohne {@link NurRolle} mit ihrer Rolle sind für sie gesperrt.
     */
    @Target(ElementType.METHOD)
    @Retention(RetentionPolicy.RUNTIME)
    public @interface ZweiFaktorEinrichtung {
    }
}
