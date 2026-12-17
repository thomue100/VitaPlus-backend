-- Kundenservice (VitaSale Modul 3, Vorgangs- und Fallmanagement): eigene CRM-Vorgänge mit Workflow, Zuständigkeit, Fristen und
-- Eskalation. Getrennt von den Portal-Anträgen (Tabelle vorgang, Modul vorgaenge): Ein CRM-Vorgang kann auf einen Antrag verweisen,
-- die Leistungsentscheidung bleibt in der Sachbearbeitung. Besitzer: Modul kundenservice.
alter table benutzer drop constraint benutzer_rolle_check;
alter table benutzer add constraint benutzer_rolle_check
    check (rolle in ('VERSICHERTER', 'SACHBEARBEITER', 'ADMIN', 'VERTRIEB', 'AUSSENDIENST', 'VERTRIEBSLEITUNG', 'PARTNERBETREUER', 'COMPLIANCE', 'AUDITOR', 'ABRECHNUNG',
                     'EXTERNER_PARTNER', 'EXTERNER_VERMITTLER', 'KUNDENBERATER', 'SERVICECENTER', 'TEAMLEITER', 'CRM_ADMINISTRATOR'));

-- CRM-Vorgänge (Nummer VG-<Jahr>-<laufende Nummer>). status = aktueller Workflow-Schritt; frist = Fristende (ISO-Datum, leer = keine)
create table servicevorgang (
    id        text primary key,
    nummer    text  not null unique,
    kunden_id text  not null,
    status    text  not null,
    frist     text  not null default '',
    daten     jsonb not null
);
create index servicevorgang_kunde_idx on servicevorgang (kunden_id);
create index servicevorgang_status_idx on servicevorgang (status, frist);

-- Vom Auftraggeber pflegbare Konfiguration (CRM-Administration): Vorgangsarten, Workflows, Eskalationsregeln
create table vorgangsart (
    code  text primary key,
    daten jsonb not null
);

create table vorgangsworkflow (
    code  text primary key,
    daten jsonb not null
);

create table eskalationsregel (
    id    text primary key,
    daten jsonb not null
);
