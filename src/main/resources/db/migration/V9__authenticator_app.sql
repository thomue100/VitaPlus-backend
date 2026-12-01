-- Zwei-Faktor-Anmeldung mit Authenticator-App (TOTP, RFC 6238) statt SMS-Code.
-- totp_geheimnis / totp_ausstehend: Schlüssel, mit AES-GCM verschlüsselt (Schlüssel TOTP_SCHLUESSEL, nicht in der Datenbank);
-- totp_ausstehend gilt nur, bis die Einrichtung mit einem Code bestätigt ist.
-- totp_letzter_schritt: zuletzt angenommenes 30-Sekunden-Fenster – jeder Code gilt nur einmal.
-- wiederherstellungscodes: SHA-256-Hashes der noch nicht verbrauchten Einmal-Codes.
alter table benutzer
    add column totp_geheimnis          text,
    add column totp_ausstehend         text,
    add column totp_letzter_schritt    bigint not null default 0,
    add column wiederherstellungscodes jsonb  not null default '[]';
