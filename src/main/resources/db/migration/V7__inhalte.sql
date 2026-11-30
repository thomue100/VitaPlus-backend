-- Inhalte & Betrieb: Hilfe-Inhalte (FAQ, Glossar, Meldungen), Feedback, Nutzungsanalyse und Fehlerprotokoll.

create table faq (
    id    text primary key,
    daten jsonb not null
);

create table glossar (
    begriff    text primary key,
    erklaerung text not null
);

create table meldung (
    id    text primary key,
    daten jsonb not null
);

create table feedback (
    id    text primary key,
    daten jsonb not null
);

-- Nur mit Einwilligung in die Nutzungsanalyse; Seiten ohne personenbezogene Kennungen
create table seitenaufruf (
    id        bigserial primary key,
    seite     text not null,
    zeitpunkt text not null
);

create table fehlereintrag (
    id        bigserial primary key,
    zeitpunkt text not null,
    quelle    text not null check (quelle in ('BACKEND', 'FRONTEND')),
    meldung   text not null,
    details   text,
    pfad      text
);
