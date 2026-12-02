package de.vitaplus.zugang;

import java.util.List;

import org.springframework.context.annotation.Configuration;
import org.springframework.core.MethodParameter;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import de.vitaplus.gemeinsam.VitaPlusEigenschaften;

/**
 * CORS ohne Credentials (Anmeldung per Bearer-Token, keine Cookies), Zugangsprüfung und {@link Anfragekontext} als Parameter.
 */
@Configuration
public class WebKonfiguration implements WebMvcConfigurer {

    private final VitaPlusEigenschaften eigenschaften;
    private final ZugangInterceptor zugang;
    private final de.vitaplus.betrieb.MessInterceptor messung;

    public WebKonfiguration(VitaPlusEigenschaften eigenschaften, ZugangInterceptor zugang, de.vitaplus.betrieb.MessInterceptor messung) {
        this.eigenschaften = eigenschaften;
        this.zugang = zugang;
        this.messung = messung;
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/api/**")
                .allowedOrigins(eigenschaften.urspruenge().toArray(String[]::new))
                .allowedMethods("GET", "POST", "PUT", "DELETE", "OPTIONS")
                .allowedHeaders("Authorization", "Content-Type", "X-VP-Sandbox", "X-VP-Einmal")
                .exposedHeaders("Content-Disposition")
                .allowCredentials(false)
                .maxAge(3600);
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(messung).addPathPatterns("/api/**");
        registry.addInterceptor(zugang).addPathPatterns("/api/**");
    }

    @Override
    public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
        resolvers.add(new HandlerMethodArgumentResolver() {
            @Override
            public boolean supportsParameter(MethodParameter parameter) {
                return parameter.getParameterType() == Anfragekontext.class;
            }

            @Override
            public Object resolveArgument(MethodParameter parameter, ModelAndViewContainer mav, NativeWebRequest request,
                                          WebDataBinderFactory binderFactory) {
                return request.getAttribute(Anfragekontext.ATTRIBUT, RequestAttributes.SCOPE_REQUEST);
            }
        });
    }
}
