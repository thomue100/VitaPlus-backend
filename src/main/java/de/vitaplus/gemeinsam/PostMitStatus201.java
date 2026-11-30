package de.vitaplus.gemeinsam;

import org.springframework.core.MethodParameter;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

/** Erfolgreiche POST-Aufrufe antworten wie im API-Vertrag mit 201. */
@RestControllerAdvice
public class PostMitStatus201 implements ResponseBodyAdvice<Object> {

    @Override
    public boolean supports(MethodParameter returnType, Class<? extends HttpMessageConverter<?>> converterType) {
        return true;
    }

    @Override
    public Object beforeBodyWrite(Object body, MethodParameter returnType, MediaType contentType,
                                  Class<? extends HttpMessageConverter<?>> converterType,
                                  ServerHttpRequest request, ServerHttpResponse response) {
        if (HttpMethod.POST.equals(request.getMethod()) && response instanceof ServletServerHttpResponse s
                && s.getServletResponse().getStatus() == HttpStatus.OK.value()) {
            response.setStatusCode(HttpStatus.CREATED);
        }
        return body;
    }
}
