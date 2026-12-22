-- Vom Wissensassistenten aus gemeldete Wissenslücken (Modul 7/8): Thema ohne Personendaten, erledigt durch die Redaktion
create table wissensluecke (
    id      text primary key,
    erstellt timestamptz not null,
    offen   boolean not null,
    daten   jsonb not null
);
create index wissensluecke_offen on wissensluecke (offen, erstellt);
