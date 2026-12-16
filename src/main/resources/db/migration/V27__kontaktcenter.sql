-- Kontaktcenter (VitaSale Modul 2, Omnichannel): Kontakte aller Kanäle mit Zuordnung zu Person und Vorgang, Kommunikationsstatus,
-- Gesprächsnotizen und simulierter Telefonie; Rückrufliste. Besitzer: Modul kundenservice.

-- Ein Kontakt (eingehend oder ausgehend) über einen Kanal. kunden_id ist leer, solange er keiner Person zugeordnet ist.
create table kundenkontakt (
    id        text primary key,
    kunden_id text,
    status    text  not null,
    eingang   text  not null,
    daten     jsonb not null
);
create index kundenkontakt_kunde_idx on kundenkontakt (kunden_id, eingang);
create index kundenkontakt_status_idx on kundenkontakt (status, eingang);

-- Vereinbarte Rückrufe mit Zeitfenster und Versuchen
create table rueckruf (
    id        text primary key,
    kunden_id text  not null,
    status    text  not null,
    faellig   text  not null,
    daten     jsonb not null
);
create index rueckruf_status_idx on rueckruf (status, faellig);
