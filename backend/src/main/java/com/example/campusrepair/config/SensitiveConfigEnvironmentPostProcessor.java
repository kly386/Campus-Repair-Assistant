package com.example.campusrepair.config;

import com.example.campusrepair.security.ConfigCrypto;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.PropertySourcesPropertyResolver;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 启动时解密配置文件中的 ENC(...) 敏感配置，支持 ${CONFIG_ENC_KEY} 或 -Dconfig.enc.key=...
 * 采用「提前扫描并插入高优先级解密 Map」方式，避免包装 PropertySource 造成递归查询。
 */
public class SensitiveConfigEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

    private static final String DECRYPTED_SOURCE_NAME = "decryptedSensitiveConfig";

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        String key = resolveKey(environment);
        Map<String, Object> decrypted = new LinkedHashMap<>();
        for (PropertySource<?> source : environment.getPropertySources()) {
            if (DECRYPTED_SOURCE_NAME.equals(source.getName())) {
                continue;
            }
            if (!(source instanceof EnumerablePropertySource<?> enumerable)) {
                continue;
            }
            for (String name : enumerable.getPropertyNames()) {
                Object raw = enumerable.getProperty(name);
                if (!(raw instanceof String text) || !ConfigCrypto.isEncrypted(text)) {
                    continue;
                }
                try {
                    decrypted.put(name, ConfigCrypto.decrypt(text, key));
                } catch (IllegalStateException e) {
                    if (key == null || key.isBlank()) {
                        throw new IllegalStateException("配置项 " + name
                                + " 使用了 ENC(...) 加密，但未提供 CONFIG_ENC_KEY / config.enc.key");
                    }
                    throw e;
                }
            }
        }
        if (!decrypted.isEmpty()) {
            environment.getPropertySources().addFirst(new MapPropertySource(DECRYPTED_SOURCE_NAME, decrypted));
        }
    }

    private String resolveKey(ConfigurableEnvironment environment) {
        PropertySourcesPropertyResolver resolver = new PropertySourcesPropertyResolver(
                environment.getPropertySources());
        String key = resolver.getProperty("config.enc.key");
        if (key == null || key.isBlank()) {
            key = System.getenv("CONFIG_ENC_KEY");
        }
        if (key == null || key.isBlank()) {
            key = environment.getProperty("CONFIG_ENC_KEY");
        }
        return key;
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 20;
    }
}
