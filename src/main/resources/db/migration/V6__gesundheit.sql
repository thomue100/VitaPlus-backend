-- Gesundheit & Prävention: Kursbuchungen, Gesundheitsziele, Challenges und Arzt-Favoriten.

create table kursbuchung (
    id          text primary key,
    benutzer_id text  not null,
    kurs_id     text  not null,
    daten       jsonb not null
);
create index kursbuchung_kurs_idx on kursbuchung (kurs_id);

create table gesundheitsziel (
    id          text primary key,
    benutzer_id text  not null,
    daten       jsonb not null
);
create index gesundheitsziel_benutzer_idx on gesundheitsziel (benutzer_id);

create table challengeteilnahme (
    benutzer_id  text  not null,
    challenge_id text  not null,
    daten        jsonb not null,
    primary key (benutzer_id, challenge_id)
);

create table arztfavorit (
    benutzer_id text not null,
    arzt_id     text not null,
    position    int  not null,
    primary key (benutzer_id, arzt_id)
);
