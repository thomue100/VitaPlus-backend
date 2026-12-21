-- Dokumente an Kontakten (Anhänge, Scans aus dem Digitalen Posteingang) mit gelesener Textebene und KI-Auswertung
create table kontakt_dokument (
    id         text primary key,
    kontakt_id text        not null,
    erstellt   timestamptz not null,
    inhalt     bytea       not null,
    daten      jsonb       not null
);
create index kontakt_dokument_kontakt_idx on kontakt_dokument (kontakt_id, erstellt);
