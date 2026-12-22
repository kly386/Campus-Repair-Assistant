package com.example.campusrepair.config;

import com.example.campusrepair.security.DecryptRequestBody;
import com.example.campusrepair.security.ParamCryptoService;
import lombok.RequiredArgsConstructor;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.RequestBodyAdvice;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;

/**
 * * @DecryptRequestBody 真正执行的地方
 * 配合 @DecryptRequestBody：在 @RequestBody 反序列化前解密信封请求体，
 * 解密后的 JSON 仍会正常走 DTO 反序列化 + @Valid 参数校验。
 */
@Component
@ControllerAdvice
@RequiredArgsConstructor
public class DecryptRequestBodyAdvice implements RequestBodyAdvice {

    private final ParamCryptoService paramCryptoService;

    @Override
    //判断是否处理
    public boolean supports(MethodParameter methodParameter, Type targetType,
                            Class<? extends HttpMessageConverter<?>> converterType) {
        return methodParameter.hasParameterAnnotation(DecryptRequestBody.class)
                || methodParameter.getMethodAnnotation(DecryptRequestBody.class) != null
                || methodParameter.getContainingClass().isAnnotationPresent(DecryptRequestBody.class);
    }

    @Override
    public HttpInputMessage beforeBodyRead(HttpInputMessage inputMessage, MethodParameter parameter,
                                           Type targetType,
                                           Class<? extends HttpMessageConverter<?>> converterType) throws IOException {
        byte[] raw = inputMessage.getBody().readAllBytes();
        String decrypted = paramCryptoService.decryptIfEnvelope(raw);
        byte[] body = decrypted == null ? raw : decrypted.getBytes(StandardCharsets.UTF_8);
        return new CachedBodyHttpInputMessage(inputMessage.getHeaders(), body);
    }

    @Override
    public Object afterBodyRead(Object body, HttpInputMessage inputMessage, MethodParameter parameter,
                                Type targetType, Class<? extends HttpMessageConverter<?>> converterType) {
        return body;
    }

    @Override
    public Object handleEmptyBody(Object body, HttpInputMessage inputMessage, MethodParameter parameter,
                                  Type targetType, Class<? extends HttpMessageConverter<?>> converterType) {
        return body;
    }
    //这是一个自定义的http输入消息
    private static final class CachedBodyHttpInputMessage implements HttpInputMessage {
        private final HttpHeaders headers;
        private final byte[] body;

        private CachedBodyHttpInputMessage(HttpHeaders headers, byte[] body) {
            this.headers = new HttpHeaders();
            this.headers.putAll(headers);
            this.headers.setContentType(MediaType.APPLICATION_JSON);
            this.headers.setContentLength(body.length);
            this.body = body;
        }

        @Override
        public InputStream getBody() {
            return new ByteArrayInputStream(body);
        }

        @Override
        public HttpHeaders getHeaders() {
            return headers;
        }
    }
}
