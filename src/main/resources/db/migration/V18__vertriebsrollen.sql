-- Rollen des Vertriebs (VitaSale): Innendienst, Außendienst und Vertriebsleitung
alter table benutzer drop constraint benutzer_rolle_check;
alter table benutzer add constraint benutzer_rolle_check
    check (rolle in ('VERSICHERTER', 'SACHBEARBEITER', 'ADMIN', 'VERTRIEB', 'AUSSENDIENST', 'VERTRIEBSLEITUNG'));
