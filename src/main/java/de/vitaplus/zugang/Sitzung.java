package de.vitaplus.zugang;

import java.time.Instant;

/**
 * Sitzung zu einem Bearer-Token. Vorläufige Sitzungen warten noch auf den SMS-Code.
 * <p>
 * Gespeichert wird nur der SHA-256-Hash des Tokens ({@link #token}); das Token selbst ({@link #roh}) kennt nur der
 * Client und es steht nur direkt nach dem Anlegen zur Verfügung.
 */
public class Sitzung {

    /** Schlüssel in der Datenbank: Hash des Tokens. */
    public String token;
    /** Token für den Client, nur nach {@link SitzungRepository#erstellen} gesetzt. */
    public transient String roh;
    public String benutzerId;
    public Instant ablauf;
    public boolean vorlaeufig;
    public int codeFehlversuche;
    public String geraet;
    public Instant erstellt;
    public Instant letzteAktivitaet;
}
