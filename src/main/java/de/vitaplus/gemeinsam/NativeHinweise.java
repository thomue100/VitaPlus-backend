package de.vitaplus.gemeinsam;

import org.springframework.aot.hint.BindingReflectionHintsRegistrar;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.RuntimeHintsRegistrar;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.ImportRuntimeHints;
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition;
import org.springframework.util.ClassUtils;

/**
 * Hinweise für das GraalVM Native Image: eigene Ressourcen (Startdaten, Formularkatalog, Kataloge, Migrationen) und
 * Reflection für alle Records des Projekts, die Jackson als Antwort oder in JSON-Dokumenten serialisiert.
 * Die Records werden beim Bauen (AOT-Verarbeitung auf der JVM) per Classpath-Scan gefunden, damit keiner vergessen wird.
 */
@Configuration(proxyBeanMethods = false)
@ImportRuntimeHints(NativeHinweise.Registrierung.class)
public class NativeHinweise {

    static class Registrierung implements RuntimeHintsRegistrar {

        @Override
        public void registerHints(RuntimeHints hints, ClassLoader classLoader) {
            for (String muster : new String[] {"startdaten/*", "formulare/*", "kataloge/*", "db/migration/*"}) {
                hints.resources().registerPattern(muster);
            }
            BindingReflectionHintsRegistrar bindung = new BindingReflectionHintsRegistrar();
            ClassPathScanningCandidateComponentProvider suche = new ClassPathScanningCandidateComponentProvider(false) {
                @Override
                protected boolean isCandidateComponent(AnnotatedBeanDefinition definition) {
                    return "java.lang.Record".equals(definition.getMetadata().getSuperClassName());
                }
            };
            suche.addIncludeFilter((leser, fabrik) -> "java.lang.Record".equals(leser.getClassMetadata().getSuperClassName()));
            for (var kandidat : suche.findCandidateComponents("de.vitaplus")) {
                try {
                    bindung.registerReflectionHints(hints.reflection(), ClassUtils.forName(kandidat.getBeanClassName(), classLoader));
                } catch (ClassNotFoundException | LinkageError e) {
                    throw new IllegalStateException("Record nicht ladbar: " + kandidat.getBeanClassName(), e);
                }
            }
        }
    }

}
