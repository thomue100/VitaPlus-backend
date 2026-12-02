-- Arztsuche: aufbereitete OpenStreetMap-Daten in das gemeinsame Schema „osm“ laden (für alle Testbestände gleich).
--   cd <ordner mit praxis.csv und plz.csv> && psql "$DATENBANK" -v ON_ERROR_STOP=1 -v quelle='Geofabrik europe/germany' -f <pfad>/laden.sql
-- Neue Tabellen werden vollständig befüllt und erst dann in einer Transaktion getauscht – die Suche bleibt währenddessen nutzbar.
-- Daten: © OpenStreetMap-Mitwirkende, Open Database License (ODbL) 1.0.

create schema if not exists osm;

drop table if exists osm.praxis_neu;
drop table if exists osm.plz_neu;

create table osm.praxis_neu (
    id              text primary key,
    art             text not null,
    name            text not null,
    fachrichtungen  text[] not null default '{}',
    strasse         text,
    hausnummer      text,
    plz             text,
    ort             text,
    telefon         text,
    webseite        text,
    oeffnungszeiten text,
    rollstuhl       text,
    lat             double precision not null,
    lon             double precision not null
);

create table osm.plz_neu (
    plz text primary key,
    ort text,
    lat double precision not null,
    lon double precision not null
);

\copy osm.praxis_neu (id, art, name, fachrichtungen, strasse, hausnummer, plz, ort, telefon, webseite, oeffnungszeiten, rollstuhl, lat, lon) from 'praxis.csv' with (format csv, header true)
\copy osm.plz_neu (plz, ort, lat, lon) from 'plz.csv' with (format csv, header true)

create index praxis_neu_lage on osm.praxis_neu (lat, lon);
create index plz_neu_ort on osm.plz_neu (lower(ort));

create table if not exists osm.stand (
    id            int primary key default 1 check (id = 1),
    geladen_am    timestamptz not null,
    quelle        text not null,
    praxen        int not null,
    postleitzahlen int not null,
    groesse_bytes bigint not null
);

begin;
drop table if exists osm.praxis;
drop table if exists osm.plz;
alter table osm.praxis_neu rename to praxis;
alter table osm.plz_neu rename to plz;
alter index osm.praxis_neu_pkey rename to praxis_pkey;
alter index osm.praxis_neu_lage rename to praxis_lage;
alter index osm.plz_neu_pkey rename to plz_pkey;
alter index osm.plz_neu_ort rename to plz_ort;
insert into osm.stand (id, geladen_am, quelle, praxen, postleitzahlen, groesse_bytes)
values (1, now(), :'quelle', (select count(*) from osm.praxis), (select count(*) from osm.plz),
        pg_total_relation_size('osm.praxis') + pg_total_relation_size('osm.plz'))
on conflict (id) do update set geladen_am = excluded.geladen_am, quelle = excluded.quelle, praxen = excluded.praxen,
    postleitzahlen = excluded.postleitzahlen, groesse_bytes = excluded.groesse_bytes;
commit;

analyze osm.praxis;
analyze osm.plz;

select praxen, postleitzahlen, pg_size_pretty(groesse_bytes) as speicher from osm.stand;
select art, count(*) from osm.praxis group by art order by 2 desc;
