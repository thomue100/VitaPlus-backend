-- Partnerportal (VitaSale Modul 15): Dokumentbibliothek, Kenntnisnahmen, Nachrichten und Benachrichtigungen. Besitzer: Modul vertrieb.

-- Dokumente der Bibliothek: für alle Partner (partner_id null, ggf. auf Partnertypen beschränkt) oder für einen Partner
create table portal_dokument (
    id         text primary key,
    partner_id text,
    kategorie  text        not null check (kategorie in ('VERTRAG', 'WERBEMATERIAL', 'INFORMATION', 'RICHTLINIE', 'ABRECHNUNG')),
    status     text        not null check (status in ('AKTIV', 'ZURUECKGEZOGEN')),
    erstellt   timestamptz not null,
    daten      jsonb       not null
);
create index portal_dokument_partner_idx on portal_dokument (partner_id);
create sequence portal_dokument_nummer_seq start 100;

-- Bestätigte Kenntnisnahme von Richtlinien und Verhaltensvorgaben (je Konto und Dokument einmal)
create table portal_kenntnisnahme (
    dokument_id text        not null,
    benutzer_id text        not null,
    zeitpunkt   timestamptz not null,
    primary key (dokument_id, benutzer_id)
);

-- Nachrichten zwischen Partnerportal und Partnerbetreuung: Kontakt, Rückfrage, Support; Beiträge im Dokument
create table portal_nachricht (
    id            text primary key,
    partner_id    text        not null,
    vermittler_id text,
    thema         text        not null check (thema in ('KONTAKT', 'RUECKFRAGE', 'SUPPORT')),
    status        text        not null check (status in ('OFFEN', 'BEANTWORTET', 'ERLEDIGT')),
    erstellt      timestamptz not null,
    geaendert     timestamptz not null,
    daten         jsonb       not null
);
create index portal_nachricht_partner_idx on portal_nachricht (partner_id);
create sequence portal_nachricht_nummer_seq start 1000;

-- Benachrichtigungen im Portal (zusätzlich geht eine E-Mail ohne Inhalte an die Person)
create table portal_benachrichtigung (
    id          text primary key,
    benutzer_id text        not null,
    zeitpunkt   timestamptz not null,
    titel       text        not null,
    text        text        not null,
    link        text,
    gelesen     boolean     not null default false
);
create index portal_benachrichtigung_benutzer_idx on portal_benachrichtigung (benutzer_id, zeitpunkt desc);
