-- Rollen des Partnermanagements (VitaSale): Partnerbetreuung, Compliance und Revision
alter table benutzer drop constraint benutzer_rolle_check;
alter table benutzer add constraint benutzer_rolle_check
    check (rolle in ('VERSICHERTER', 'SACHBEARBEITER', 'ADMIN', 'VERTRIEB', 'AUSSENDIENST', 'VERTRIEBSLEITUNG', 'PARTNERBETREUER', 'COMPLIANCE', 'AUDITOR'));
