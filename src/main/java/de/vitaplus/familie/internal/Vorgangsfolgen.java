package de.vitaplus.familie.internal;

import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import de.vitaplus.vorgaenge.VorgangZurueckgezogen;

/** Folgen von Vorgängen für die Familienversicherung */
@Component
class Vorgangsfolgen {

    private final JdbcClient jdbc;

    Vorgangsfolgen(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Antrag auf Familienversicherung zurückgezogen: die dafür vorgemerkten Angehörigen entfernen */
    @EventListener
    public void vorgangZurueckgezogen(VorgangZurueckgezogen e) {
        if ("FAMILIENVERSICHERUNG".equals(e.typ())) {
            jdbc.sql("delete from familienmitglied where daten ->> 'vorgangId' = ?").param(e.vorgangId()).update();
        }
    }
}
