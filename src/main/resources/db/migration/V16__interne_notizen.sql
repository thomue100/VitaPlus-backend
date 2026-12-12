-- Interne Notizen der Sachbearbeitung liegen getrennt vom Vorgangsdokument: Das Dokument (daten) erhält auch die
-- versicherte Person, die Notizen nur die Sachbearbeitung. Bisher im Dokument gespeicherte Notizen werden verschoben.
alter table vorgang add column notizen jsonb not null default '[]';
update vorgang
   set notizen = daten -> 'daten' -> 'notizen',
       daten   = daten #- '{daten,notizen}'
 where jsonb_typeof(daten -> 'daten' -> 'notizen') = 'array';
