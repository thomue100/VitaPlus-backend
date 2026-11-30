-- Grundlage: Benutzer, Sitzungen, Registrierung, Passwort-Rücksetzung und Dateien.
-- Zeitpunkte, die das Frontend anzeigt, werden wie in der Simulation als lokale ISO-Zeit (Europe/Berlin) gespeichert.

create table systemzustand (
    id            int primary key check (id = 1),
    wartungsmodus boolean not null default false,
    wartungstext  text    not null,
    version       text    not null,
    stoerung      boolean not null default false
);

create table benutzer (
    id                    text primary key,
    rolle                 text    not null check (rolle in ('VERSICHERTER', 'SACHBEARBEITER', 'ADMIN')),
    email                 text    not null,
    passwort_hash         text    not null,
    versichertennummer    text,
    vorname               text    not null,
    nachname              text    not null,
    geburtsdatum          date    not null,
    konto                 text    not null default 'AKTIV' check (konto in ('AKTIV', 'SELBST_GESPERRT', 'GELOESCHT', 'NICHT_AKTIVIERT')),
    gesperrt              boolean not null default false,
    fehlversuche          int     not null default 0,
    zwei_faktor_aktiv     boolean not null default false,
    zwei_faktor_code      text    not null,
    aktivierungscode      text,
    letzter_login         text,
    passwort_geaendert_am text,
    bekannte_geraete      jsonb   not null default '[]',
    -- Übrige Profilangaben (Adresse, Bank, Tarif, Einstellungen …) bis die Bereiche eigene Tabellen bekommen
    profil                jsonb   not null default '{}'
);
create unique index benutzer_email_uk on benutzer (lower(email));
create unique index benutzer_versichertennummer_uk on benutzer (versichertennummer) where versichertennummer is not null;

create table sitzung (
    token             text primary key,
    benutzer_id       text        not null references benutzer (id) on delete cascade,
    ablauf            timestamptz not null,
    vorlaeufig        boolean     not null,
    code_fehlversuche int         not null default 0,
    geraet            text        not null,
    erstellt          timestamptz not null,
    letzte_aktivitaet timestamptz not null
);
create index sitzung_benutzer_idx on sitzung (benutzer_id);

-- Mitglieder ohne Online-Zugang (Grundlage der Registrierung)
create table stammdatensatz (
    versichertennummer text primary key,
    geburtsdatum       date    not null,
    registriert        boolean not null default false,
    daten              jsonb   not null
);

create table passwort_reset_token (
    token       text primary key,
    benutzer_id text        not null references benutzer (id) on delete cascade,
    gueltig_bis timestamptz not null
);

create table epa_akte (
    benutzer_id    text primary key references benutzer (id) on delete cascade,
    gesundheits_id text  not null,
    daten          jsonb not null
);

create table vollmacht (
    id             text primary key,
    benutzer_id    text    not null references benutzer (id) on delete cascade,
    email          text    not null,
    status         text    not null,
    online_zugriff boolean not null,
    daten          jsonb   not null
);

create table gesundheitskarte (
    id                  text primary key,
    benutzer_id         text  not null references benutzer (id) on delete cascade,
    familienmitglied_id text,
    daten               jsonb not null
);

create table familienmitglied (
    id                   text primary key,
    hauptversicherter_id text  not null references benutzer (id) on delete cascade,
    daten                jsonb not null
);

create table nachricht (
    id          text primary key,
    benutzer_id text  not null references benutzer (id) on delete cascade,
    datum       text  not null,
    daten       jsonb not null
);

create table benachrichtigung (
    id          text primary key,
    benutzer_id text    not null references benutzer (id) on delete cascade,
    zeitpunkt   text    not null,
    kategorie   text    not null,
    titel       text    not null,
    text        text    not null,
    link        text,
    gelesen     boolean not null default false
);

create table protokolleintrag (
    id          text primary key,
    benutzer_id text,
    akteur_id   text,
    zeitpunkt   text not null,
    ereignis    text not null,
    details     text not null,
    geraet      text,
    stufe       text not null check (stufe in ('INFO', 'WARNUNG', 'KRITISCH'))
);
create index protokolleintrag_benutzer_idx on protokolleintrag (benutzer_id);

-- Versand über E-Mail-, SMS- und Briefkanal; im Demo-Betrieb nur protokolliert
create table ausgehende_nachricht (
    id             text primary key,
    kanal          text        not null check (kanal in ('EMAIL', 'SMS', 'BRIEF')),
    an             text        not null,
    betreff        text        not null,
    text           text        not null,
    zeitpunkt      text        not null,
    link           jsonb,
    gelesen        boolean     not null default false,
    empfaenger_id  text,
    ohne_anmeldung boolean     not null default false,
    erstellt       timestamptz not null default now()
);

create table datei (
    id             text primary key,
    name           text   not null,
    groesse_bytes  bigint not null,
    mime_type      text   not null,
    hochgeladen_am text   not null,
    benutzer_id    text,
    inhalt         bytea  not null
);
