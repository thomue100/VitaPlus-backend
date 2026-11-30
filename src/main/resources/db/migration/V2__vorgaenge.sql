-- Vorgänge (Anträge, Erstattungen, Krankmeldungen, Meldungen über die Website).
-- Das Dokument in `daten` hat dieselbe Form wie im API-Vertrag; die Spalten daneben dienen Abfragen und Eindeutigkeit.

create table vorgang (
    id             text primary key,
    vorgangsnummer text not null unique,
    -- 'extern' bei Meldungen über die Website ohne Konto (Mitgliedsantrag, Todesfall)
    benutzer_id    text not null,
    typ            text not null,
    status         text not null,
    erstellt_am    text not null,
    geaendert_am   text not null,
    daten          jsonb not null
);
create index vorgang_benutzer_idx on vorgang (benutzer_id, erstellt_am desc);

-- Laufende Nummer für Vorgangsnummern (VP-<Jahr>-<Nummer>); startet hinter den Startdaten
create sequence vorgangsnummer_seq start with 2000;

create index nachricht_vorgang_idx on nachricht ((daten ->> 'vorgangId'));
create index familienmitglied_hauptversicherter_idx on familienmitglied (hauptversicherter_id);
