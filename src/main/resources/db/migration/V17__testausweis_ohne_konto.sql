-- Testausweise auch für Mitglieder ohne Online-Zugang: Identifizierung bei der Registrierung.
-- Die Benutzer-ID kommt erst mit der Registrierung dazu; bis dahin ordnet die Versichertennummer den Ausweis zu.
alter table testausweis alter column benutzer_id drop not null;
alter table testausweis add column versichertennummer text;
create unique index testausweis_versichertennummer_idx on testausweis (versichertennummer) where versichertennummer is not null;
