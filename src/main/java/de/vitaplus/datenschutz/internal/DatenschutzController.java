package de.vitaplus.datenschutz.internal;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.datenschutz.Berechtigungskonzept;
import de.vitaplus.datenschutz.Loeschkonzept;
import de.vitaplus.zugang.Anfragekontext;
import de.vitaplus.zugang.Zugang.NurRolle;
import tools.jackson.databind.node.ObjectNode;

/**
 * VitaSale Modul 10: Datenschutz. Löschkonzept und Berechtigungskonzept für Datenschutz und Revision (lesend), das
 * Berechtigungskonzept auch für die CRM-Administration; den Löschlauf startet nur der Datenschutz.
 */
@RestController
public class DatenschutzController {

    private static final String DS = Benutzer.DATENSCHUTZ, AU = Benutzer.AUDITOR, CA = Benutzer.CRM_ADMINISTRATOR;

    private final Loeschkonzept loeschkonzept;
    private final Berechtigungskonzept berechtigungen;

    DatenschutzController(Loeschkonzept loeschkonzept, Berechtigungskonzept berechtigungen) {
        this.loeschkonzept = loeschkonzept;
        this.berechtigungen = berechtigungen;
    }

    @NurRolle({DS, AU})
    @GetMapping("/api/datenschutz/loeschkonzept")
    public ObjectNode loeschkonzept(Anfragekontext k) {
        return loeschkonzept.uebersicht(k.angemeldet());
    }

    @NurRolle(DS)
    @PostMapping("/api/datenschutz/loeschlauf")
    public ObjectNode loeschlauf(Anfragekontext k) {
        return loeschkonzept.jetztAusfuehren(k.angemeldet());
    }

    @NurRolle({DS, AU, CA})
    @GetMapping("/api/datenschutz/berechtigungskonzept")
    public ObjectNode berechtigungskonzept() {
        return berechtigungen.ansicht();
    }
}
