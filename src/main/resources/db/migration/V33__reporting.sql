-- Reporting (VitaSale Modul 9, Reporting, Analytics und Business Intelligence): persönliche Dashboards, Berichtsabos und die Ablage
-- der automatisch erzeugten Berichtsstände. Die Berichte selbst rechnet das Modul aus anonymen Fakten der Fachmodule (keine eigene
-- Kopie von Personendaten). Neue Rolle VERTRIEBSCONTROLLING. Besitzer: Modul reporting.
alter table benutzer drop constraint benutzer_rolle_check;
alter table benutzer add constraint benutzer_rolle_check
    check (rolle in ('VERSICHERTER', 'SACHBEARBEITER', 'ADMIN', 'VERTRIEB', 'AUSSENDIENST', 'VERTRIEBSLEITUNG', 'PARTNERBETREUER', 'COMPLIANCE', 'AUDITOR', 'ABRECHNUNG',
                     'EXTERNER_PARTNER', 'EXTERNER_VERMITTLER', 'KUNDENBERATER', 'SERVICECENTER', 'TEAMLEITER', 'CRM_ADMINISTRATOR', 'WISSENSREDAKTION',
                     'BESCHWERDEMANAGEMENT', 'MARKETING', 'VERTRIEBSCONTROLLING'));

create table berichtsdashboard (
    benutzer_id text primary key,
    daten       jsonb not null
);

create table berichtsabo (
    id          text primary key,
    benutzer_id text not null,
    daten       jsonb not null
);
create index berichtsabo_benutzer on berichtsabo (benutzer_id);

create table berichtsstand (
    id          text primary key,
    benutzer_id text not null,
    erstellt    timestamptz not null,
    daten       jsonb not null
);
create index berichtsstand_benutzer on berichtsstand (benutzer_id, erstellt);
