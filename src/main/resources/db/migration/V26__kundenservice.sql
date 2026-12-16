-- Kundenservice (VitaSale Modul 1, Versichertenübersicht 360°): Rollen Kundenberatung und Servicecenter, interne Hinweise
-- zu Versicherten und Interessenten, letzter Abgleich mit dem Bestandssystem. Besitzer: Modul kundenservice.
alter table benutzer drop constraint benutzer_rolle_check;
alter table benutzer add constraint benutzer_rolle_check
    check (rolle in ('VERSICHERTER', 'SACHBEARBEITER', 'ADMIN', 'VERTRIEB', 'AUSSENDIENST', 'VERTRIEBSLEITUNG', 'PARTNERBETREUER', 'COMPLIANCE', 'AUDITOR', 'ABRECHNUNG',
                     'EXTERNER_PARTNER', 'EXTERNER_VERMITTLER', 'KUNDENBERATER', 'SERVICECENTER'));

-- Interne Bearbeitungshinweise je Kunden-ID (K-<Versichertennummer> bzw. I-<Lead-Nummer>). Nie für die versicherte Person sichtbar.
-- sichtbarkeit SERVICE: Kundenberatung, Servicecenter und Sachbearbeitung; LEISTUNG: nur Sachbearbeitung (Gesundheitsbezug).
create table kundenhinweis (
    id           text primary key,
    kunden_id    text        not null,
    sichtbarkeit text        not null check (sichtbarkeit in ('SERVICE', 'LEISTUNG')),
    erstellt     text        not null,
    daten        jsonb       not null
);
create index kundenhinweis_kunde_idx on kundenhinweis (kunden_id, erstellt);

-- Zuletzt aus dem Bestandssystem (führend) gelesene Angaben je Kunde. Ist das Bestandssystem nicht erreichbar, zeigt die
-- Übersicht diesen Stand und kennzeichnet ihn als nicht aktuell.
create table kundenabgleich (
    kunden_id text primary key,
    stand     text        not null,
    daten     jsonb       not null
);

-- Einstellungen des Kundenservice (Demo: Erreichbarkeit des Bestandssystems)
create table kundenservice_einstellung (
    schluessel text primary key,
    daten      jsonb not null
);
