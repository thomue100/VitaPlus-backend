/**
 * Reporting (VitaSale, Pflichtenheft Modul 9): Standardberichte (Versichertenentwicklung, Kontakte, Vorgänge, Bearbeitungszeiten,
 * Beschwerden, Servicequalität, Kampagnen, Partner, Vermittlung, Vergütung, Produktivität je Team, Automatisierung), persönliche
 * Dashboards, Filter, Zeitraum, Organisationsfilter, Drill-down bis zum Aggregat, CSV-Export und Berichtsabos mit Ablage in VitaSale.
 * Die Zahlen kommen als anonyme Fakten über {@link de.vitaplus.gemeinsam.Berichtsquelle} aus den Fachmodulen; kleine Zahlen (1–4 Fälle)
 * werden in Aufschlüsselungen ausgeblendet.
 */
@ApplicationModule(displayName = "Reporting")
package de.vitaplus.reporting;

import org.springframework.modulith.ApplicationModule;
