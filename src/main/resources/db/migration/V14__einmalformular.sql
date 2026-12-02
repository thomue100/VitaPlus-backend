-- Fragebögen mit Einmal-PIN per Brief (ohne Benutzerkonto beantwortbar)
create table einmalformular (
    id           text primary key,
    kennung      text not null unique,
    benutzer_id  text not null,
    typ          text not null,
    anlass       text not null,
    status       text not null,
    pin_hash     text,
    fehlversuche int not null default 0,
    briefe       int not null default 1,
    versendet    date not null,
    zustellung   date not null,
    gueltig_bis  date not null,
    erinnert     date,
    daten        text,
    kontext      text,
    vorgang_id   text,
    abgesendet   timestamptz,
    weg          text,
    von          text,
    erstellt     timestamptz not null
);
create index einmalformular_benutzer_idx on einmalformular (benutzer_id);

-- Kurzlebiger Zugang nach der Freischaltung: gilt nur für genau ein Einmalformular
create table einmal_zugang (
    token_hash        text primary key,
    einmalformular_id text not null,
    ablauf            timestamptz not null
);
