-- Partnerportal (VitaSale Modul 15): externe Konten für Partnerunternehmen und Vermittler
alter table benutzer drop constraint benutzer_rolle_check;
alter table benutzer add constraint benutzer_rolle_check
    check (rolle in ('VERSICHERTER', 'SACHBEARBEITER', 'ADMIN', 'VERTRIEB', 'AUSSENDIENST', 'VERTRIEBSLEITUNG', 'PARTNERBETREUER', 'COMPLIANCE', 'AUDITOR', 'ABRECHNUNG',
                     'EXTERNER_PARTNER', 'EXTERNER_VERMITTLER'));
-- Externe Konten haben kein Geburtsdatum
alter table benutzer alter column geburtsdatum drop not null;

-- Einmal-Links des Portals: Bestätigung der Registrierung, Einladung von Vermittlern, neues Passwort (nur der Hash wird gespeichert)
create table portal_token (
    token_hash  text primary key,
    art         text        not null check (art in ('AKTIVIERUNG', 'EINLADUNG', 'PASSWORT')),
    benutzer_id text        not null,
    gueltig_bis timestamptz not null,
    erstellt    timestamptz not null default now()
);
create index portal_token_benutzer on portal_token (benutzer_id);
