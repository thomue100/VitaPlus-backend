-- KI-Assistenz (VitaSale Modul 8, KI und intelligente Automatisierung): Protokoll aller KI-Vorschläge mit der Entscheidung der
-- Mitarbeitenden (übernommen, geändert, abgelehnt; Löschung nach 12 Monaten), Versionen der Textmodelle und Trainingsbeispiele aus
-- Korrekturen (pseudonymisiert, erst nach Freigabe im Training). Keine neue Rolle. Besitzer: Modul assistenz.
create table ki_vorschlag (
    id          text primary key,
    komponente  text not null,
    objekt_art  text not null,
    objekt_id   text not null,
    erstellt    timestamptz not null,
    status      text not null,
    daten       jsonb not null
);
create index ki_vorschlag_objekt on ki_vorschlag (objekt_art, objekt_id);
create index ki_vorschlag_erstellt on ki_vorschlag (erstellt);

create table ki_modell (
    komponente  text not null,
    version     integer not null,
    erstellt    timestamptz not null,
    daten       jsonb not null,
    primary key (komponente, version)
);

create table ki_beispiel (
    id          text primary key,
    komponente  text not null,
    status      text not null,
    erstellt    timestamptz not null,
    daten       jsonb not null
);
create index ki_beispiel_status on ki_beispiel (komponente, status);
