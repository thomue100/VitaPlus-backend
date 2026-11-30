package de.vitaplus.gemeinsam;

/** Fachlicher Fehler, der als „Problem Details“ (RFC 9457) beim Frontend ankommt. */
public class ApiFehler extends RuntimeException {

    private final int status;
    private final String feld;
    private final String code;
    private final transient Object details;

    public ApiFehler(int status, String meldung) {
        this(status, meldung, null, null, null);
    }

    public ApiFehler(int status, String meldung, String feld) {
        this(status, meldung, feld, null, null);
    }

    public ApiFehler(int status, String meldung, String feld, String code) {
        this(status, meldung, feld, code, null);
    }

    public ApiFehler(int status, String meldung, String feld, String code, Object details) {
        super(meldung, null, false, false);
        this.status = status;
        this.feld = feld;
        this.code = code;
        this.details = details;
    }

    public int status() { return status; }

    public String feld() { return feld; }

    public String code() { return code; }

    public Object details() { return details; }
}
