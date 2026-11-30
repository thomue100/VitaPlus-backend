package de.vitaplus.zugang;

import java.time.Instant;

/** Sitzung zu einem Bearer-Token. Vorläufige Sitzungen warten noch auf den SMS-Code. */
public class Sitzung {

    public String token;
    public String benutzerId;
    public Instant ablauf;
    public boolean vorlaeufig;
    public int codeFehlversuche;
    public String geraet;
    public Instant erstellt;
    public Instant letzteAktivitaet;
}
