package de.vitaplus;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;

class ArztsucheTest extends TestBasis {

    private void beispieldaten() {
        jdbc.sql("drop schema if exists osm cascade").update();
        jdbc.sql("create schema osm").update();
        jdbc.sql("""
                create table osm.praxis (id text primary key, art text not null, name text not null, fachrichtungen text[] not null default '{}',
                  strasse text, hausnummer text, plz text, ort text, telefon text, webseite text, oeffnungszeiten text, rollstuhl text,
                  lat double precision not null, lon double precision not null)""").update();
        jdbc.sql("create table osm.plz (plz text primary key, ort text, lat double precision not null, lon double precision not null)").update();
        jdbc.sql("create table osm.stand (id int primary key, geladen_am timestamptz not null, quelle text not null, praxen int not null, postleitzahlen int not null, groesse_bytes bigint not null)").update();
        jdbc.sql("insert into osm.stand values (1, now(), 'Test', 5, 3, 1000)").update();
        jdbc.sql("insert into osm.plz values ('10405', 'Berlin', 52.5378, 13.4237), ('10115', 'Berlin', 52.5323, 13.3846), ('28195', 'Bremen', 53.0793, 8.8017)").update();
        jdbc.sql("""
                insert into osm.praxis (id, art, name, fachrichtungen, strasse, hausnummer, plz, ort, rollstuhl, lat, lon) values
                ('n1', 'ARZTPRAXIS', 'Praxis Dr. Nah', '{Allgemeinmedizin}', 'Lindenallee', '1', '10405', 'Berlin', 'yes', 52.5380, 13.4240),
                ('n2', 'ARZTPRAXIS', 'Kinderarztpraxis Mitte', '{"Kinder- und Jugendmedizin"}', 'Torstraße', '5', '10115', 'Berlin', 'no', 52.5300, 13.3900),
                ('w3', 'APOTHEKE', 'Linden-Apotheke', '{}', 'Lindenallee', '3', '10405', 'Berlin', null, 52.5390, 13.4250),
                ('n4', 'ZAHNARZT', 'Zahnarztpraxis Weit', '{Zahnmedizin}', 'Am Rand', '9', '14467', 'Potsdam', null, 52.4000, 13.0600),
                ('r5', 'ARZTPRAXIS', 'Praxis an der Weser', '{Allgemeinmedizin}', 'Domsheide', '1', '28195', 'Bremen', null, 53.0750, 8.8100)""").update();
    }

    @Test
    @DisplayName("Arztsuche: ohne Daten nicht verfügbar; PLZ/Ort, Umkreis, Fachrichtung, Freitext mit Synonym, Entfernung, Merkliste")
    void suche() throws Exception {
        jdbc.sql("drop schema if exists osm cascade").update();
        assertThat(get("/api/aerzte?ort=10405", null).body().path("verfuegbar").asBoolean()).isFalse();
        beispieldaten();

        JsonNode r = get("/api/aerzte?ort=10405&umkreis=5", null).body();
        assertThat(r.path("verfuegbar").asBoolean()).isTrue();
        assertThat(r.path("treffer").asInt()).isEqualTo(3);
        assertThat(r.path("ergebnisse").get(0).path("id").asString()).isEqualTo("n1");
        assertThat(r.path("ergebnisse").get(0).path("entfernungKm").asDouble()).isLessThan(0.2);
        assertThat(r.path("stand").path("praxen").asInt()).isEqualTo(5);
        assertThat(get("/api/aerzte?ort=10405&umkreis=50", null).body().path("treffer").asInt()).isEqualTo(4);
        assertThat(get("/api/aerzte?ort=Bremen&umkreis=10", null).body().path("ergebnisse").get(0).path("name").asString()).isEqualTo("Praxis an der Weser");
        assertThat(get("/api/aerzte?ort=Brem&umkreis=10", null).body().path("mittelpunkt").path("ort").asString()).isEqualTo("Bremen");
        assertThat(get("/api/aerzte?ort=10405&umkreis=5&fachrichtung=Apotheke", null).body().path("ergebnisse").get(0).path("id").asString()).isEqualTo("w3");
        assertThat(get("/api/aerzte?ort=10405&umkreis=5&fachrichtung=Kinder-%20und%20Jugendmedizin", null).body().path("treffer").asInt()).isEqualTo(1);
        assertThat(get("/api/aerzte?ort=10405&umkreis=5&q=kinderarzt", null).body().path("ergebnisse").get(0).path("id").asString()).isEqualTo("n2");
        assertThat(get("/api/aerzte?ort=10405&umkreis=5&q=hausarzt", null).body().path("ergebnisse").get(0).path("id").asString()).isEqualTo("n1");
        assertThat(get("/api/aerzte?ort=10405&umkreis=5&rollstuhl=true", null).body().path("treffer").asInt()).isEqualTo(1);
        assertThat(get("/api/aerzte?ort=99999", null).status()).isEqualTo(404);
        assertThat(get("/api/aerzte?ort=10405&umkreis=7", null).status()).isEqualTo(400);
        assertThat(get("/api/aerzte?ort=10405&q=100%25", null).body().path("treffer").asInt()).isZero();

        String anna = anmelden(ANNA, ANNA_PW);
        // Ohne Ortsangabe: Postleitzahl der angemeldeten Person
        assertThat(get("/api/aerzte?umkreis=2", anna).body().path("mittelpunkt").path("plz").asString()).isEqualTo("10405");
        assertThat(post("/api/aerzte/n1/favorit", null, anna).status()).isEqualTo(201);
        assertThat(get("/api/aerzte?ort=10405&umkreis=2", anna).body().path("ergebnisse").get(0).path("favorit").asBoolean()).isTrue();
        assertThat(get("/api/aerzte/favoriten", anna).body().get(0).path("name").asString()).isEqualTo("Praxis Dr. Nah");
        assertThat(get("/api/aerzte/favoriten", anna).body().size()).isEqualTo(1);
        assertThat(post("/api/aerzte/n999/favorit", null, anna).status()).isEqualTo(404);
        assertThat(loeschen("/api/aerzte/n1/favorit", anna).status()).isEqualTo(200);
        assertThat(get("/api/aerzte/favoriten", anna).body().size()).isZero();
    }
}
