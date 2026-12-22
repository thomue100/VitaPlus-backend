-- Datenschutz (VitaSale Modul 10): neue Rolle DATENSCHUTZ; Protokoll der Löschläufe (nur Anzahlen je Regel, keine Inhalte).
-- Besitzer: Modul datenschutz.
alter table benutzer drop constraint benutzer_rolle_check;
alter table benutzer add constraint benutzer_rolle_check
    check (rolle in ('VERSICHERTER', 'SACHBEARBEITER', 'ADMIN', 'VERTRIEB', 'AUSSENDIENST', 'VERTRIEBSLEITUNG', 'PARTNERBETREUER', 'COMPLIANCE', 'AUDITOR', 'ABRECHNUNG',
                     'EXTERNER_PARTNER', 'EXTERNER_VERMITTLER', 'KUNDENBERATER', 'SERVICECENTER', 'TEAMLEITER', 'CRM_ADMINISTRATOR', 'WISSENSREDAKTION',
                     'BESCHWERDEMANAGEMENT', 'MARKETING', 'VERTRIEBSCONTROLLING', 'DATENSCHUTZ'));

create table loeschlauf (
    id        text primary key,
    tag       date not null,
    zeitpunkt timestamptz not null,
    daten     jsonb not null
);
create index loeschlauf_tag on loeschlauf (tag desc, zeitpunkt desc);
