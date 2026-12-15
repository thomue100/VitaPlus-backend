-- Vergütung (VitaSale): Vergütungsmodelle, Vermittlungen, Buchungen und Abrechnungen. Besitzer: Modul vertrieb.
-- Prüfungen und Freigaben stehen im Revisionsprotokoll (partner_protokoll).

-- Vergütungsmodelle je Partnertyp mit „gültig ab“; Änderungen nur als neue Version mit Compliance-Freigabe
create table verguetungsmodell (
    id         text primary key,
    typ        text        not null,
    gueltig_ab date        not null,
    status     text        not null,
    erstellt   timestamptz not null,
    daten      jsonb       not null
);
create index verguetungsmodell_typ_idx on verguetungsmodell (typ, gueltig_ab);
create sequence verguetungsmodell_nummer_seq start 100;

-- Vermittlungen: je Lead mit Vermittler-ID eine; Stand des Partners bei der Übermittlung, Bewertung und Berechnungsgrundlage im Dokument
create table vermittlung (
    id                 text primary key,
    lead_id            text        not null unique,
    partner_id         text        not null,
    vermittler_id      text        not null,
    status             text        not null,
    versichertennummer text,
    erstellt           timestamptz not null,
    daten              jsonb       not null
);
create index vermittlung_partner_idx on vermittlung (partner_id);
create index vermittlung_status_idx on vermittlung (status);
create index vermittlung_versicherter_idx on vermittlung (versichertennummer);
create sequence vermittlung_nummer_seq start 1000;

-- Buchungen: Vergütung, Storno, Korrektur und Vortrag; gehen in die Abrechnung der nächsten Periode ein
create table verguetungsbuchung (
    nr            bigserial primary key,
    partner_id    text        not null,
    vermittlung_id text,
    art           text        not null,
    status        text        not null,
    betrag_cent   bigint      not null,
    abrechnung_id text,
    erstellt      timestamptz not null,
    daten         jsonb       not null
);
create index verguetungsbuchung_partner_idx on verguetungsbuchung (partner_id, status);
create index verguetungsbuchung_vermittlung_idx on verguetungsbuchung (vermittlung_id);

-- Abrechnungen je Partner und Periode (Kalendermonat) mit Rechnung oder Gutschrift, Prüfung, Zahlungsfreigabe und Zahlung
create table abrechnung (
    id         text primary key,
    partner_id text        not null,
    periode    text        not null,
    status     text        not null,
    erstellt   timestamptz not null,
    daten      jsonb       not null,
    unique (partner_id, periode)
);
create sequence abrechnung_nummer_seq start 1000;

-- Einstellungen der Vergütung (z. B. Mitgliederzahl für das Werbebudget, zuletzt abgeschlossene Periode)
create table verguetung_einstellung (
    schluessel text primary key,
    daten      jsonb not null
);
