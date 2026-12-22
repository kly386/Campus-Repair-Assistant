package com.example.campusrepair.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 跨域配置
 *
 * @Description 前后端分离下 CORS 白名单配置，仅放行配置的站点，禁止任意源带凭证访问
 *哪些前端来可以访问后端
 * @Author 开璐瑶
 * @Date 2026-09-22
 * @Version 1.0
 */
@Configuration
public class CorsConfig {

    @Value("${app.cors.allowed-origins}")
    private String[] allowedOrigins;

    @Bean
    public WebMvcConfigurer corsConfigurer() {
        return new WebMvcConfigurer() {
            @Override
            public void addCorsMappings(CorsRegistry registry) {
                registry.addMapping("/api/**")
                        .allowedOriginPatterns(allowedOrigins)//来源白名单
                        .allowedMethods("GET", "POST", "PUT", "DELETE")
                        .allowedHeaders("*")
                        // 前端需要读取 traceId，便于报错时直接展示给用户
                        .exposedHeaders("X-Trace-Id")
                        .allowCredentials(true)
                        .maxAge(3600);
            }
        };
    }
}