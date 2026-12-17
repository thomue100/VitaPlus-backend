-- Marketing (VitaSale Modul 5, Marketing Automation und Mitgliederbindung): Kampagnen, Kommunikationsvorlagen,
-- Kommunikationsstrecken, Versandprotokoll mit Reaktionen (je Person, Token für Klick/Abmeldung/Antwort) und Widersprüche gegen
-- Informationen. Neue Rolle MARKETING. Besitzer: Modul marketing (getrennt von den Fachdaten, Pflichtenheft 12.4).
alter table benutzer drop constraint benutzer_rolle_check;
alter table benutzer add constraint benutzer_rolle_check
    check (rolle in ('VERSICHERTER', 'SACHBEARBEITER', 'ADMIN', 'VERTRIEB', 'AUSSENDIENST', 'VERTRIEBSLEITUNG', 'PARTNERBETREUER', 'COMPLIANCE', 'AUDITOR', 'ABRECHNUNG',
                     'EXTERNER_PARTNER', 'EXTERNER_VERMITTLER', 'KUNDENBERATER', 'SERVICECENTER', 'TEAMLEITER', 'CRM_ADMINISTRATOR', 'WISSENSREDAKTION',
                     'BESCHWERDEMANAGEMENT', 'MARKETING'));

-- App-Mitteilungen des Marketings erscheinen im Demo-Postausgang (Kanal PUSH)
alter table ausgehende_nachricht drop constraint ausgehende_nachricht_kanal_check;
alter table ausgehende_nachricht add constraint ausgehende_nachricht_kanal_check check (kanal in ('EMAIL', 'SMS', 'BRIEF', 'PUSH'));

create table kampagne (
    id    text primary key,
    daten jsonb not null
);

create table kommunikationsvorlage (
    id    text primary key,
    daten jsonb not null
);

create table kommunikationsstrecke (
    id    text primary key,
    daten jsonb not null
);

create table kampagnenversand (
    id        text primary key,
    quelle_id text not null,
    kunden_id text not null,
    token     text not null unique,
    daten     jsonb not null
);
create index kampagnenversand_quelle_idx on kampagnenversand (quelle_id);
create index kampagnenversand_kunde_idx on kampagnenversand (kunden_id);
-- je Kampagne bzw. Streckenschritt höchstens eine Sendung je Person
create unique index kampagnenversand_einmal_idx on kampagnenversand (quelle_id, kunden_id);

create table werbewiderspruch (
    kunden_id text primary key,
    daten     jsonb not null
);
