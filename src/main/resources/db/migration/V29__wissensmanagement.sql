-- Kundenservice (VitaSale Modul 7, Wissensmanagement): Wissensartikel mit Versionen, Freigabe im Vier-Augen-Prinzip,
-- Gültigkeitszeiträumen, Zielrollen und regionalen Besonderheiten. Neue Rolle WISSENSREDAKTION. Besitzer: Modul kundenservice.
alter table benutzer drop constraint benutzer_rolle_check;
alter table benutzer add constraint benutzer_rolle_check
    check (rolle in ('VERSICHERTER', 'SACHBEARBEITER', 'ADMIN', 'VERTRIEB', 'AUSSENDIENST', 'VERTRIEBSLEITUNG', 'PARTNERBETREUER', 'COMPLIANCE', 'AUDITOR', 'ABRECHNUNG',
                     'EXTERNER_PARTNER', 'EXTERNER_VERMITTLER', 'KUNDENBERATER', 'SERVICECENTER', 'TEAMLEITER', 'CRM_ADMINISTRATOR', 'WISSENSREDAKTION'));

-- Ein Artikel (Nummer WA-<laufende Nummer>) mit allen Fassungen in daten.versionen; art ist fest, alles Inhaltliche ist versioniert.
create table wissensartikel (
    id    text primary key,
    art   text  not null,
    daten jsonb not null
);
create index wissensartikel_art_idx on wissensartikel (art);
