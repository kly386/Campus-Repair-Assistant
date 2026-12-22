package com.example.campusrepair.config;

import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.Arrays;

/**
 * 生产环境密钥自检：prod profile 下禁止使用仓库里的默认弱密钥/默认数据库口令。
 * 不满足时直接启动失败，防止把开发默认配置带上线。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ProductionSecretGuard {

    private final Environment environment;

    //Spring 创建这个对象并完成依赖注入后，自动执行一次 `check()`。
    @PostConstruct
    public void check() {
        //只检查生产环境
        boolean prod = Arrays.stream(environment.getActiveProfiles())
                .anyMatch(p -> p.equalsIgnoreCase("prod") || p.equalsIgnoreCase("production"));
        if (!prod) {
            return;
        }
        //检查JWT密钥
        String jwt = environment.getProperty("app.jwt.secret", "");
        if (jwt.isBlank() || jwt.contains("campus-repair-jwt-secret") || jwt.length() < 32) {
            throw new IllegalStateException("生产环境必须通过 JWT_SECRET 配置至少 32 字节随机密钥");
        }
        //检查数据库密码
        String dbPassword = environment.getProperty("spring.datasource.password", "");
        if (dbPassword.isBlank() || dbPassword.equals("root") || dbPassword.contains("ChangeMe_123")) {
            throw new IllegalStateException("生产环境必须通过环境变量覆盖默认数据库密码");
        }
        //检查minio密钥
        String minioSecret = environment.getProperty("file.minio.secret-key", "");
        if (minioSecret.contains("ChangeMe_123") || minioSecret.equals("admin")) {
            throw new IllegalStateException("生产环境必须通过 MINIO_SECRET_KEY 覆盖默认 MinIO 密钥");
        }
        log.info("[SECURITY] 生产环境敏感配置基础自检通过");
    }
}
