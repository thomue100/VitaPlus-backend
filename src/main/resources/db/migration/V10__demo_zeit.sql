-- Demo-Zeit je Testbestand: Fachliche Daten (Fristen, Altersgrenzen, Grenzwerte des Jahres) richten sich nach dem
-- um versatz_tage verschobenen Datum. Sitzungen, Zwei-Faktor-Codes und Drosselung laufen immer auf der echten Uhr.
create table demo_zeit (
    id           int primary key default 1 check (id = 1),
    versatz_tage int not null default 0
);
insert into demo_zeit (id, versatz_tage) values (1, 0);
