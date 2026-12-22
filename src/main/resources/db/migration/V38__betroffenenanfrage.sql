-- VitaSale Modul 10 (B10b): Anfragen von Betroffenen nach Art. 15–21 DSGVO mit Monatsfrist (Art. 12 Abs. 3 DSGVO), Modul datenschutz
create table betroffenenanfrage (
    id            text primary key,
    kunden_id     text not null,
    status        text not null,
    eingang       date not null,
    abgeschlossen date,
    daten         jsonb not null
);
create index betroffenenanfrage_kunde on betroffenenanfrage (kunden_id);
create index betroffenenanfrage_status on betroffenenanfrage (status);
