package de.vitaplus;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import de.vitaplus.formulare.Formularbeschreibung;
import de.vitaplus.formulare.Formularpruefung;
import de.vitaplus.formulare.Formularpruefung.FeldFehler;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class FormularregelnTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final LocalDate HEUTE = LocalDate.of(2026, 12, 1);

    private static JsonNode j(String s) {
        return JSON.readTree(s.replace('\'', '"'));
    }

    /** Formular mit Gruppe, Liste mit berechnetem Alter, bedingtem Pflichtfeld, Schritt mit Bedingung und Kontextbedingung */
    private static final JsonNode DEF = j("""
            {'code':'TEST','schritte':[
              {'titel':'Start','felder':[
                {'name':'beginn','typ':'datum','pflicht':true},
                {'name':'art','typ':'radio','pflicht':true,'optionen':[{'wert':'A','text':'A'},{'wert':'B','text':'B'},
                   {'wert':'P','text':'Partner','sichtbarWenn':{'nicht':{'feld':'_kontext.partnerVorhanden','gleich':true}}}]},
                {'name':'einkommen','typ':'gruppe','label':'Einkommen','unterfelder':[
                  {'name':'minijob','typ':'betrag','min':0},
                  {'name':'miete','typ':'betrag','min':0,'sichtbarWenn':{'feld':'art','gleich':'B'},'pflicht':true}]},
                {'name':'summe','typ':'anzeige','quelle':'_summe','format':'betrag'},
                {'name':'grund','typ':'text','pflichtWenn':{'eine':[{'feld':'_summe','groesser':500},{'feld':'art','gleich':'A'}]}},
                {'name':'personen','typ':'liste','berechnet':[{'name':'_alter','art':'alter','geburtsdatum':'geburtsdatum','stichtag':'/beginn'}],
                 'unterfelder':[
                   {'name':'geburtsdatum','typ':'datum','pflicht':true},
                   {'name':'taetigkeit','typ':'text','pflicht':true,'sichtbarWenn':{'alle':[{'feld':'_alter','mindestens':18},{'nicht':{'feld':'partner','gleich':true}}]}},
                   {'name':'partner','typ':'checkbox'}]}]},
              {'titel':'Nur bei B','sichtbarWenn':{'feld':'art','gleich':'B'},'felder':[{'name':'nachweis','typ':'text','pflicht':true}]}
            ],
            'berechnet':[{'name':'_summe','art':'summe','teile':[{'feld':'einkommen.minijob'},{'feld':'einkommen.miete','faktor':0.5}]}]}
            """);

    @Test
    @DisplayName("Bedingungen: Vergleiche auf Punktpfaden, alle/eine/nicht verschachtelt, Zahlenvergleiche")
    void bedingungen() {
        JsonNode d = j("{'a':{'b':5},'c':'X','leer':''}");
        assertThat(Formularpruefung.bedingungErfuellt(j("{'feld':'a.b','groesser':4}"), d)).isTrue();
        assertThat(Formularpruefung.bedingungErfuellt(j("{'feld':'a.b','kleiner':5}"), d)).isFalse();
        assertThat(Formularpruefung.bedingungErfuellt(j("{'alle':[{'feld':'c','in':['X','Y']},{'nicht':{'feld':'leer','gesetzt':true}}]}"), d)).isTrue();
        assertThat(Formularpruefung.bedingungErfuellt(j("{'eine':[{'feld':'c','gleich':'Z'},{'feld':'fehlt','ungleich':1}]}"), d)).isTrue();
        assertThat(Formularpruefung.bedingungErfuellt(j("{'feld':'fehlt','mindestens':0}"), d)).isFalse();
        assertThat(Formularpruefung.bedingungErfuellt(j("{'feld':'c','nichtIn':['X']}"), d)).isFalse();
    }

    @Test
    @DisplayName("Berechnete Werte: Alter je Listeneintrag zum Stichtag des Formulars, Summe über eine Gruppe")
    void berechnung() {
        ObjectNode voll = Formularpruefung.mitBerechnung(DEF, j("{'beginn':'2027-01-01','einkommen':{'minijob':300,'miete':400},'personen':[{'geburtsdatum':'2009-01-01'},{'geburtsdatum':'2009-01-02'}]}"),
                j("{'partnerVorhanden':false}"), HEUTE);
        assertThat(voll.path("_summe").asDouble()).isEqualTo(500);
        assertThat(voll.path("personen").get(0).path("_alter").asInt()).isEqualTo(18);
        assertThat(voll.path("personen").get(1).path("_alter").asInt()).isEqualTo(17);
        assertThat(voll.path("_kontext").path("partnerVorhanden").asBoolean()).isFalse();
    }

    @Test
    @DisplayName("Prüfung: Fehlerpfade in Gruppen und Listen, bedingte Pflicht, Schritt mit Bedingung, Option abhängig vom Kontext")
    void pruefung() {
        JsonNode daten = j("{'beginn':'2027-01-01','art':'B','einkommen':{'minijob':600},'personen':[{'geburtsdatum':'2000-01-01'},{'geburtsdatum':'2000-01-01','partner':true}]}");
        List<String> felder = Formularpruefung.pruefeFormular(DEF, daten, null, HEUTE, j("{}")).stream().map(FeldFehler::feld).toList();
        assertThat(felder).containsExactly("einkommen.miete", "grund", "personen[0].taetigkeit", "nachweis");
        // Art A: Miete und Schritt 2 entfallen, Grund wird Pflicht
        List<String> a = Formularpruefung.pruefeFormular(DEF, j("{'beginn':'2027-01-01','art':'A','personen':[]}"), null, HEUTE, j("{}")).stream().map(FeldFehler::feld).toList();
        assertThat(a).containsExactly("grund");
        // Option „P“ nur ohne vorhandenen Partner
        assertThat(Formularpruefung.pruefeFormular(DEF, j("{'beginn':'2027-01-01','art':'P','grund':'x'}"), 0, HEUTE, j("{'partnerVorhanden':true}")))
                .extracting(FeldFehler::feld).containsExactly("art");
        assertThat(Formularpruefung.pruefeFormular(DEF, j("{'beginn':'2027-01-01','art':'P','grund':'x'}"), 0, HEUTE, j("{'partnerVorhanden':false}"))).isEmpty();
    }

    @Test
    @DisplayName("Bereinigen: ausgeblendete Felder, Schritte und Listeneinträge sowie berechnete Werte entfallen")
    void bereinigen() {
        JsonNode daten = j("{'beginn':'2027-01-01','art':'A','grund':'g','nachweis':'weg','_summe':1,'einkommen':{'minijob':1,'miete':2},"
                + "'personen':[{'geburtsdatum':'2015-01-01','taetigkeit':'weg','_alter':9}]}");
        ObjectNode r = Formularpruefung.bereinige(DEF, daten, JSON.createObjectNode(), HEUTE, null);
        assertThat(r.has("nachweis")).isFalse();
        assertThat(r.has("_summe")).isFalse();
        assertThat(r.path("einkommen").has("miete")).isFalse();
        assertThat(r.path("einkommen").path("minijob").asInt()).isEqualTo(1);
        assertThat(r.path("personen").get(0).has("taetigkeit")).isFalse();
        assertThat(r.path("personen").get(0).has("_alter")).isFalse();
    }

    @Test
    @DisplayName("Schema: Regeln mit scope „#“, bedingte Pflicht als if/then auch in Gruppen und Listen, Berechnungen und Kontext in der Definition")
    void schema() {
        ObjectNode d = new Formularbeschreibung(HEUTE, new Formularbeschreibung.Auswahlkontext(List.of(), List.of(), List.of(), j("{'partnerVorhanden':true}"))).beschreiben(DEF);
        JsonNode schema = d.path("schema");
        assertThat(schema.path("required").toString()).isEqualTo("[\"beginn\",\"art\"]");
        assertThat(schema.path("allOf").toString()).contains("\"then\":{\"properties\":{\"einkommen\":{\"required\":[\"miete\"]}},\"required\":[\"einkommen\"]}");
        assertThat(schema.path("allOf").toString()).contains("\"anyOf\"");
        assertThat(schema.path("properties").path("art").path("oneOf")).hasSize(2);
        assertThat(schema.path("properties").path("personen").path("items").path("allOf").toString()).contains("\"minimum\":18");
        JsonNode kategorien = d.path("uischema").path("elements");
        assertThat(kategorien.get(1).path("rule").path("condition").path("scope").asString()).isEqualTo("#");
        assertThat(kategorien.get(0).path("elements").get(2).path("type").asString()).isEqualTo("Group");
        assertThat(kategorien.get(0).path("elements").get(2).path("elements").get(1).path("scope").asString()).isEqualTo("#/properties/einkommen/properties/miete");
        assertThat(kategorien.get(0).path("elements").get(3).path("options").path("anzeige").asString()).isEqualTo("_summe");
        assertThat(d.path("berechnungen").path("listen").get(0).path("pfad").asString()).isEqualTo("personen");
        assertThat(d.path("kontext").path("partnerVorhanden").asBoolean()).isTrue();
    }
}
