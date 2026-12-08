-- Elektronisches Meldeverfahren beim Kassenwechsel (§ 175 SGB V) mit der simulierten anderen Krankenkasse:
-- ZUGANG = Wechsel zur VitaPlus (Meldung an die bisherige Kasse), ABGANG = Wechsel weg (Meldung der neuen Kasse).
create table kassenwahlmeldung (
    id          text primary key,
    benutzer_id text,
    vorgang_id  text,
    status      text        not null,
    daten       jsonb       not null,
    erstellt    timestamptz not null
);
create index kassenwahlmeldung_benutzer_idx on kassenwahlmeldung (benutzer_id);

-- Im Testbestand angekündigte Änderungen des Zusatzbeitrags (zusätzlich zum festen Verlauf)
create table zusatzbeitragsaenderung (
    ab          date primary key,
    satz        numeric(5, 2) not null,
    bekanntgabe date          not null
);
