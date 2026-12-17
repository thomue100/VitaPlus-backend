-- VitaSale Modul 4: Servicecenter und Mitarbeiterverwaltung (Modul kundenservice).

-- Teams des Kundenservice mit Standort (Servicecenter), Abteilung und Teamleitung.
create table serviceteam (
    id    text primary key,
    daten jsonb not null
);

-- Profil je Mitarbeiterin oder Mitarbeiter im Kundenservice: Team, Abteilungen, Skills, Anwesenheit.
create table mitarbeiterprofil (
    benutzer_id text primary key,
    daten       jsonb not null
);

-- Festgeschriebene Tageswerte für das Service-Dashboard. schluessel: GESAMT (alle Eingänge) oder Benutzer-ID (persönliche Werte).
-- Gelöscht nach Ablauf der Aufbewahrungsfrist (90 Tage).
create table servicekennzahl (
    tag        date not null,
    schluessel text not null,
    daten      jsonb not null,
    primary key (tag, schluessel)
);

-- Stichproben-Bewertungen einzelner Kontakte (Coaching); Löschung nach Ablauf von daten.loeschenAm.
create table gespraechsbewertung (
    id    text primary key,
    daten jsonb not null
);
