-- Prüfsumme (SHA-256) hochgeladener Dateien für die Duplikatprüfung bei Erstattungen
alter table datei add column if not exists pruefsumme text;
create index if not exists datei_pruefsumme_idx on datei (benutzer_id, pruefsumme);
