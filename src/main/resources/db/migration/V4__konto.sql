-- Persönliche Daten & Konto: Einwilligungen (mit Verlauf) und Änderungshistorie der Stammdaten.

create table einwilligung (
    id          text primary key,
    benutzer_id text  not null references benutzer (id) on delete cascade,
    code        text  not null,
    daten       jsonb not null,
    unique (benutzer_id, code)
);

create table aenderungshistorie (
    id          text primary key,
    benutzer_id text  not null references benutzer (id) on delete cascade,
    zeitpunkt   text  not null,
    daten       jsonb not null
);
create index aenderungshistorie_benutzer_idx on aenderungshistorie (benutzer_id, zeitpunkt desc);

-- Weitere Bestände als JSON-Dokument je Person; die Bereiche dazu (Bonus, Termine, Leistungsdaten) folgen in Phase 5
create table bonusmassnahme (
    id          text primary key,
    benutzer_id text  not null,
    daten       jsonb not null
);
create index bonusmassnahme_benutzer_idx on bonusmassnahme (benutzer_id);

create table termin (
    id          text primary key,
    benutzer_id text  not null,
    daten       jsonb not null
);
create index termin_benutzer_idx on termin (benutzer_id);

create table leistungsdatum (
    id          text primary key,
    benutzer_id text  not null,
    daten       jsonb not null
);
create index leistungsdatum_benutzer_idx on leistungsdatum (benutzer_id);
