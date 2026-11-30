-- Reihenfolge des Anlegens: IDs sind zufällig, Listen sollen aber wie in der Simulation in der Reihenfolge erscheinen,
-- in der die Einträge angelegt wurden. Eine gemeinsame Sequenz nummeriert alle Dokumente fortlaufend; bestehende Zeilen
-- erhalten ihre Nummer in der gespeicherten Reihenfolge.
create sequence reihenfolge_seq;

do $$
declare
    t text;
begin
    foreach t in array array['benutzer', 'vollmacht', 'gesundheitskarte', 'familienmitglied', 'nachricht', 'benachrichtigung',
        'protokolleintrag', 'ausgehende_nachricht', 'datei', 'vorgang', 'pflegeakte', 'beitragsbuchung', 'zuzahlung', 'dokument',
        'einwilligung', 'aenderungshistorie', 'bonusmassnahme', 'termin', 'leistungsdatum', 'arbeitgebermeldung',
        'krankengeldzahlung', 'kursbuchung', 'gesundheitsziel', 'faq', 'meldung', 'feedback']
    loop
        execute format('alter table %I add column nr bigint not null default nextval(''reihenfolge_seq'')', t);
    end loop;
end $$;
