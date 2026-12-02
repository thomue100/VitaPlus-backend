-- Demo-Identitätsanbieter: Testausweise der Testpersonen und laufende Identifizierungen (simuliert, je Testbestand).
create table testausweis (
    id           text primary key,
    benutzer_id  text not null,
    pin_hash     text not null,
    fehlversuche int  not null default 0,
    gesperrt     boolean not null default false,
    daten        jsonb not null
);
create index testausweis_benutzer_idx on testausweis (benutzer_id);

create table ausweis_vorgang (
    id          text primary key,
    zweck       text not null,
    status      text not null,
    ausweis_id  text,
    code_hash   text,
    erstellt    timestamptz not null,
    ablauf      timestamptz not null
);
