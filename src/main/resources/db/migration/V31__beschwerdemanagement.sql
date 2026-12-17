-- Kundenservice (VitaSale Modul 6, Beschwerde- und Qualitätsmanagement): Beschwerden sind CRM-Vorgänge der Art BESCHWERDE
-- (Tabelle servicevorgang, Angaben in daten.beschwerde). Neue Rolle BESCHWERDEMANAGEMENT. Zufriedenheitsbefragungen nach dem
-- Abschluss ohne Bezug zum Vorgang; nach der Antwort oder Fristablauf auch ohne Bezug zur Person. Besitzer: Modul kundenservice.
alter table benutzer drop constraint benutzer_rolle_check;
alter table benutzer add constraint benutzer_rolle_check
    check (rolle in ('VERSICHERTER', 'SACHBEARBEITER', 'ADMIN', 'VERTRIEB', 'AUSSENDIENST', 'VERTRIEBSLEITUNG', 'PARTNERBETREUER', 'COMPLIANCE', 'AUDITOR', 'ABRECHNUNG',
                     'EXTERNER_PARTNER', 'EXTERNER_VERMITTLER', 'KUNDENBERATER', 'SERVICECENTER', 'TEAMLEITER', 'CRM_ADMINISTRATOR', 'WISSENSREDAKTION',
                     'BESCHWERDEMANAGEMENT'));

create table zufriedenheitsbefragung (
    id    text primary key,
    daten jsonb not null
);
