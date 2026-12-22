-- VitaSale Modul 10 (B10c): Überwachung auffälliger Zugriffe, Modul datenschutz
-- Aufrufe der Versichertenübersicht (nur für die Regeln, kurz aufbewahrt)
create table datenzugriff (
    id          bigserial primary key,
    benutzer_id text not null,
    kunden_id   text not null,
    zeitpunkt   timestamptz not null
);
create index datenzugriff_benutzer on datenzugriff (benutzer_id, zeitpunkt);

-- Meldungen an den Datenschutz mit Bewertung
create table zugriffsmeldung (
    id          text primary key,
    regel       text not null,
    benutzer_id text not null,
    kunden_id   text,
    tag         date not null,
    status      text not null,
    bewertet    date,
    daten       jsonb not null
);
create index zugriffsmeldung_suche on zugriffsmeldung (regel, benutzer_id, tag);

-- Besonders geschützte Datensätze (Mitarbeitende, Personen des öffentlichen Lebens)
create table schutzvermerk (
    kunden_id text primary key,
    daten     jsonb not null
);
