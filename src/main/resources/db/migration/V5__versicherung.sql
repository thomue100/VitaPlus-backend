-- Versicherung & Beiträge: Meldungen der Arbeitgeber und Krankengeldzahlungen (je Person, als JSON-Dokument).

create table arbeitgebermeldung (
    id          text primary key,
    benutzer_id text  not null,
    daten       jsonb not null
);
create index arbeitgebermeldung_benutzer_idx on arbeitgebermeldung (benutzer_id);

create table krankengeldzahlung (
    id          text primary key,
    benutzer_id text  not null,
    daten       jsonb not null
);
create index krankengeldzahlung_benutzer_idx on krankengeldzahlung (benutzer_id);
