package com.example.campusrepair.config;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 拦截器注册配置
 * 鉴权+操作日志拦截配置。
 *
 * <p>操作日志拦截器注册在鉴权拦截器之前（order 更小），因此被 401/403 提前拒绝的请求
 * 也能记录一条操作日志；排除埋点上报与验证码轮询，避免产生大量无意义日志。
 * 其他业务接口统一经过 {@link AuthInterceptor}，刷新接口本身不需要 access Token，
 * 但会在控制器内校验 refresh Token。</p>
 */
@Configuration
//Lombok 自动生成构造方法，把需要的拦截器注入进来：
@RequiredArgsConstructor
//`WebMvcConfigurer` 是 Spring MVC 提供的配置入口
public class WebAuthConfig implements WebMvcConfigurer {

    private final AuthInterceptor authInterceptor;//鉴权
    private final OperationLogInterceptor operationLogInterceptor;//操作日志

    //重写方法
    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        //操作日志拦截器
        registry.addInterceptor(operationLogInterceptor)
                .addPathPatterns("/api/**")
                .excludePathPatterns(
                        "/api/track/**",
                        "/api/auth/captcha",
                        "/error"
                )
                .order(0);
        //鉴权拦截器
        registry.addInterceptor(authInterceptor)
                .addPathPatterns("/api/**")
                .excludePathPatterns(  //以下的不记录（排除）
                        "/api/auth/captcha",
                        "/api/auth/login",
                        "/api/auth/register",
                        "/api/auth/reset-password",
                        "/api/auth/code/send",
                        "/api/auth/sms/send",
                        "/api/auth/sms/login",
                        "/api/auth/email/send",
                        "/api/auth/email/login",
                        "/api/auth/wx/qrcode",
                        "/api/auth/wx/state",
                        "/api/auth/wx/callback",
                        "/api/auth/wx/mock/**",
                        "/api/auth/refresh",
                        "/api/system/node",
                        "/error"
                )
                .order(10);
    }
}
