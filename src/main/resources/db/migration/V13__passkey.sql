-- Passkeys (WebAuthn): öffentliche Schlüssel je Benutzer und kurzlebige Challenges
create table passkey (
    id           text primary key,
    benutzer_id  text not null,
    schluessel   bytea not null,
    alg          int not null,
    zaehler      bigint not null default 0,
    name         text not null,
    erstellt     timestamptz not null,
    zuletzt      timestamptz
);
create index passkey_benutzer_idx on passkey (benutzer_id);

create table webauthn_challenge (
    challenge   text primary key,
    zweck       text not null,
    benutzer_id text,
    ablauf      timestamptz not null
);
