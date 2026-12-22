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

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 启动时解密配置文件中的 ENC(...) 敏感配置，支持 ${CONFIG_ENC_KEY} 或 -Dconfig.enc.key=...
 * 采用「提前扫描并插入高优先级解密 Map」方式，避免包装 PropertySource 造成递归查询。
 */
public class SensitiveConfigEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {
    //解密结果属性元的固定名字
    private static final String DECRYPTED_SOURCE_NAME = "decryptedSensitiveConfig";

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        //1. 加载.env环境变量
        loadLocalDotEnv(environment);
        //2.取得主密钥
        String key = resolveKey(environment);
        //3.准备解密结果
        Map<String, Object> decrypted = new LinkedHashMap<>();
        //4.遍历配置来源
        for (PropertySource<?> source : environment.getPropertySources()) {
            if (DECRYPTED_SOURCE_NAME.equals(source.getName())) {
                continue;
            }
            if (!(source instanceof EnumerablePropertySource<?> enumerable)) {
                continue;
            }
            for (String name : enumerable.getPropertyNames()) {
                //5.判断是否加密
                Object raw = enumerable.getProperty(name);
                if (!(raw instanceof String text) || !ConfigCrypto.isEncrypted(text)) {
                    continue;
                }
                try {
                    //6.解密 调用 ConfigCrypto.decrypt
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
        //7.解密结果插入最高优先级，spring查询配置时，会优先找到明文。
        if (!decrypted.isEmpty()) {
            environment.getPropertySources().addFirst(new MapPropertySource(DECRYPTED_SOURCE_NAME, decrypted));
        }
    }

    /**
     * 本地开发兼容：若工作目录或其上级存在被 .gitignore 忽略的 .env，则作为最低优先级属性源加载；
     * 真实环境变量优先级更高，生产环境仍推荐直接注入环境变量。
     */
    private void loadLocalDotEnv(ConfigurableEnvironment environment) {
        if (environment.getPropertySources().contains("localDotEnv")) {
            return;
        }
        //取得当前程序启动目录
        Path dir = Path.of("").toAbsolutePath();
        //从当前目录开始最多向上找4层
        for (int depth = 0; depth < 4 && dir != null; depth++, dir = dir.getParent()) {
            //找到第一个env时停下
            Path candidate = dir.resolve(".env");
            if (!Files.isRegularFile(candidate)) {
                continue;
            }
            Map<String, Object> values = new LinkedHashMap<>();
            //处理内容： 去掉 UTF-8 BOM | 去掉首尾空格 | 忽略空行和 `#` 注释 | 按第一个 `=` 切分 | 去掉值两端的单引号或双引号
            try {
                List<String> lines = Files.readAllLines(candidate, StandardCharsets.UTF_8);
                for (int i = 0; i < lines.size(); i++) {
                    String line = lines.get(i);
                    if (i == 0 && line != null && line.startsWith("\uFEFF")) {
                        line = line.substring(1);
                    }
                    line = line == null ? "" : line.trim();
                    if (line.isEmpty() || line.startsWith("#")) {
                        continue;
                    }
                    int idx = line.indexOf('=');
                    if (idx <= 0) {
                        continue;
                    }
                    String name = line.substring(0, idx).trim();
                    String value = line.substring(idx + 1).trim();
                    if (value.length() >= 2 && ((value.startsWith("\"") && value.endsWith("\""))
                            || (value.startsWith("'") && value.endsWith("'")))) {
                        value = value.substring(1, value.length() - 1);
                    }
                    if (!value.isEmpty()) {
                        values.put(name, value);
                    }
                }
                //出现异常
            } catch (IOException e) {
                return;
            }
            if (!values.isEmpty()) {
                environment.getPropertySources().addLast(new MapPropertySource("localDotEnv", values));
            }
            return;
        }
    }

    private String resolveKey(ConfigurableEnvironment environment) {
        // 创建一个能按照优先级查询整个spring environment的解析器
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
