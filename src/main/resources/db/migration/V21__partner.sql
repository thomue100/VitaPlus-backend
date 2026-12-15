-- Partnermanagement (VitaSale): Partnertypen, Partner, Vermittler, Betreuung und revisionsfähiges Protokoll. Besitzer: Modul vertrieb.

-- Konfigurierbare Partnertypen (Nachweise je Typ, Vergütung möglich, Vertragspflicht, höchstens n Vermittler)
create table partnertyp (
    schluessel text primary key,
    reihenfolge int   not null,
    daten       jsonb not null
);

-- Partner (Unternehmen, Vertriebspartner, Werber …); Verträge mit Versionen und Nachweise stehen im Dokument
create table partner (
    id           text primary key,
    status       text        not null,
    typ          text        not null references partnertyp (schluessel),
    region       text,
    betreuer_id  text,
    vertragsende date,
    erstellt     timestamptz not null,
    daten        jsonb       not null
);
create index partner_status_idx on partner (status);
create index partner_betreuer_idx on partner (betreuer_id);

-- Vermittler: Personen, die für einen Partner vermitteln; die Vermittler-ID (VM-…) ist der Schlüssel und bleibt unverändert
create table vermittler (
    id         text primary key,
    partner_id text        not null references partner (id),
    status     text        not null,
    erstellt   timestamptz not null,
    daten      jsonb       not null
);
create index vermittler_partner_idx on vermittler (partner_id);

-- Betreuung: Kontakte, Besuchsberichte, Telefonate, E-Mails, Notizen, Termine, Aufgaben und Wiedervorlagen
create table partner_betreuung (
    nr         bigserial primary key,
    partner_id text        not null references partner (id),
    zeitpunkt  timestamptz not null,
    faellig    date,
    erledigt   boolean     not null default false,
    daten      jsonb       not null
);
create index partner_betreuung_partner_idx on partner_betreuung (partner_id, nr);

-- Revisionsprotokoll: nur anhängen. Jeder Eintrag enthält den Hash seines Vorgängers (Kette); daten als Text, damit der Hash
-- über genau die gespeicherten Bytes nachgerechnet werden kann.
create table partner_protokoll (
    nr                bigserial primary key,
    zeitpunkt         timestamptz not null,
    partner_id        text,
    objekt            text        not null,
    objekt_id         text,
    aktion            text        not null,
    wer_id            text,
    daten             text        not null,
    vorheriger_hash   text        not null,
    hash              text        not null
);
create index partner_protokoll_partner_idx on partner_protokoll (partner_id, nr);

create function partner_protokoll_unveraenderlich() returns trigger language plpgsql as $$
begin
    raise exception 'Das Partnerprotokoll kann nicht geändert oder gelöscht werden';
end;
$$;
create trigger partner_protokoll_schutz before update or delete on partner_protokoll
    for each row execute function partner_protokoll_unveraenderlich();

create sequence partner_nummer_seq start 1100;
create sequence vermittler_nummer_seq start 1100;

-- Leads: Zuordnung zu Partner und Vermittler (Vermittlung)
alter table lead add column partner_id text;
alter table lead add column vermittler_id text;
create index lead_partner_idx on lead (partner_id);
