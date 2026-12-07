package de.vitaplus.betrieb.internal;

import de.vitaplus.betrieb.internal.MessInterceptor;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Meldet die Messung der Anfragen an. Sie läuft vor allen anderen Interceptors, also auch vor der Zugangsprüfung. */
@Configuration
public class MessKonfiguration implements WebMvcConfigurer {

    private final MessInterceptor messung;

    public MessKonfiguration(MessInterceptor messung) {
        this.messung = messung;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(messung).addPathPatterns("/api/**").order(Ordered.HIGHEST_PRECEDENCE);
    }
}
