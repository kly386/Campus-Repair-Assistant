package com.example.campusrepair.ai;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URI;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AI 全项目类扫描测试（TestSpark 扫描结果的结构化兜底）：
 * 扫描 backend/target/classes 下 com.example.campusrepair 的全部主类，
 * 确保每个类都能被类加载器正常加载、结构可反射读取。
 * 具体业务行为由已有单元测试和 ai 包下各 *AiTest 断言。
 */
class AiProjectAllClassesTest {

    @Test
    void everyBackendMainClassShouldBeLoadable() throws Exception {
        Set<String> classNames = scanMainClassNames();
        assertTrue(classNames.size() >= 250, "扫描到的后端主类数量异常：" + classNames.size());

        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        int checked = 0;
        for (String className : classNames) {
            Class<?> type = Class.forName(className, false, loader);
            assertNotNull(type);
            assertTrue(type.getPackageName().startsWith("com.example.campusrepair"));
            checked++;
        }
        assertTrue(checked == classNames.size());
    }

    private Set<String> scanMainClassNames() throws Exception {
        // 直接定位主代码输出目录（target/classes），避免误扫 target/test-classes
        URL location = com.example.campusrepair.CampusRepairApplication.class
                .getProtectionDomain().getCodeSource().getLocation();
        assertNotNull(location, "未找到后端主代码输出目录");
        URI uri = location.toURI();
        Path classesRoot = Path.of(uri);
        Path root = classesRoot.resolve("com/example/campusrepair");
        assertTrue(Files.isDirectory(root), "未找到主代码 com/example/campusrepair 目录: " + root);
        Set<String> names = new TreeSet<>();
        try (Stream<Path> paths = Files.walk(root)) {
            paths.filter(path -> path.toString().endsWith(".class"))
                    .forEach(path -> {
                        String relative = root.relativize(path).toString().replace('\\', '/');
                        if (relative.contains("$")) {
                            return;
                        }
                        String className = "com.example.campusrepair."
                                + relative.substring(0, relative.length() - ".class".length())
                                .replace('/', '.');
                        names.add(className);
                    });
        }
        return names;
    }
}
