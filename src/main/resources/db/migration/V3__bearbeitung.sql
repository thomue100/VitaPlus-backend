-- Welche Bereiche der Startdaten schon geladen sind; neue Bereiche ergänzt der StartdatenLader beim Start.
create table startdaten_bereich (
    bereich text primary key
);
insert into startdaten_bereich (bereich) select 'benutzer' where exists (select 1 from systemzustand);
insert into startdaten_bereich (bereich) select 'vorgaenge' where exists (select 1 from vorgang);

-- Postfach: Ordner und Lesestatus werden oft abgefragt
create index nachricht_benutzer_idx on nachricht (benutzer_id, datum desc);
create index benachrichtigung_benutzer_idx on benachrichtigung (benutzer_id, zeitpunkt desc);
create index vorgang_status_idx on vorgang (status);
