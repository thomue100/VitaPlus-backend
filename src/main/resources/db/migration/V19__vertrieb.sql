-- Vertrieb (VitaSale): Interessenten (Leads) vor dem Beitritt und ihre Historie. Besitzer: Modul vertrieb.
create table lead (
    id            text primary key,
    nummer        text        not null unique,
    status        text        not null,
    zustaendig_id text,
    gebiet        text,
    quelle        text        not null,
    vorgang_id    text unique,
    einladung     text unique,
    wiedervorlage date,
    erstellt      timestamptz not null,
    daten         jsonb       not null
);
create index lead_status_idx on lead (status);
create index lead_zustaendig_idx on lead (zustaendig_id);

-- Statuswechsel, Kontakte, Notizen und Systemereignisse je Lead (nur anhängen, nie ändern)
create table lead_ereignis (
    nr        bigserial primary key,
    lead_id   text        not null references lead (id) on delete cascade,
    zeitpunkt timestamptz not null,
    daten     jsonb       not null
);
create index lead_ereignis_lead_idx on lead_ereignis (lead_id, nr);

create sequence lead_nummer_seq start 1100;
