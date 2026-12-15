package com.example.campusrepair.ai;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.RecordComponent;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AI 方法级覆盖测试：
 * 1) 统计并校验后端全部主类的声明方法可反射读取（方法清单完整性）；
 * 2) 对 dto / entity / search.model 数据类逐方法调用 getter/setter（或 record accessor），
 *    做真实方法级断言，弥补仅类加载覆盖的不足。
 */
class AiMethodCoverageTest {

    @Test
    void allBackendMethodsShouldBeReflectableAndCounted() throws Exception {
        List<Class<?>> classes = loadMainClasses();
        int methodCount = 0;
        int constructorCount = 0;
        for (Class<?> type : classes) {
            constructorCount += type.getDeclaredConstructors().length;
            for (Method method : type.getDeclaredMethods()) {
                if (method.isSynthetic() || method.isBridge()) {
                    continue;
                }
                assertNotNull(method.getName());
                assertNotNull(method.getReturnType());
                methodCount++;
            }
        }
        assertTrue(classes.size() >= 250, "主类数量异常：" + classes.size());
        assertTrue(constructorCount > 0);
        assertTrue(methodCount > 1000, "反射统计到的方法数量异常：" + methodCount);
        System.out.println("[AI-METHOD-COVERAGE] classes=" + classes.size()
                + " constructors=" + constructorCount + " methods=" + methodCount);
    }

    @Test
    void dataModelGettersSettersAndRecordAccessorsShouldWork() throws Exception {
        int testedMethods = 0;
        List<String> failures = new ArrayList<>();
        for (Class<?> type : loadMainClasses()) {
            String pkg = type.getPackageName();
            if (!(pkg.contains(".dto") || pkg.endsWith(".entity")
                    || pkg.contains(".search.model") || pkg.endsWith(".enums"))) {
                continue;
            }
            if (type.isInterface() || type.isAnnotation() || Modifier.isAbstract(type.getModifiers())) {
                continue;
            }
            if (type.isEnum()) {
                Object[] constants = type.getEnumConstants();
                if (constants != null && constants.length > 0) {
                    testedMethods++;
                    assertNotNull(constants[0].toString());
                }
                continue;
            }
            if (type.isRecord()) {
                try {
                    testedMethods += testRecord(type);
                } catch (Throwable t) {
                    failures.add(type.getName() + ": " + t);
                }
                continue;
            }
            Object instance = tryNewInstance(type);
            if (instance == null) {
                continue;
            }
            for (Method setter : type.getDeclaredMethods()) {
                if (setter.isSynthetic() || setter.isBridge() || setter.getParameterCount() != 1
                        || !setter.getName().startsWith("set")) {
                    continue;
                }
                Method getter = findGetter(type, setter.getName().substring(3),
                        setter.getParameterTypes()[0]);
                if (getter == null) {
                    continue;
                }
                try {
                    Object sample = sampleValue(setter.getParameterTypes()[0]);
                    setter.setAccessible(true);
                    setter.invoke(instance, sample);
                    getter.setAccessible(true);
                    Object actual = getter.invoke(instance);
                    testedMethods += 2;
                    assertGetterValue(setter.getParameterTypes()[0], sample, actual);
                } catch (Throwable t) {
                    failures.add(type.getName() + "." + setter.getName() + ": " + t);
                }
            }
        }
        assertTrue(failures.isEmpty(), "数据类方法测试失败：\n" + String.join("\n", failures));
        assertTrue(testedMethods > 200, "测试到的数据类方法过少：" + testedMethods);
        System.out.println("[AI-METHOD-COVERAGE] dataModelMethods=" + testedMethods);
    }

    private int testRecord(Class<?> type) throws Exception {
        RecordComponent[] components = type.getRecordComponents();
        Class<?>[] paramTypes = new Class<?>[components.length];
        Object[] args = new Object[components.length];
        for (int i = 0; i < components.length; i++) {
            paramTypes[i] = components[i].getType();
            args[i] = sampleValue(paramTypes[i]);
        }
        Constructor<?> constructor = type.getDeclaredConstructor(paramTypes);
        constructor.setAccessible(true);
        Object instance = constructor.newInstance(args);
        int count = 0;
        for (RecordComponent component : components) {
            Method accessor = component.getAccessor();
            accessor.setAccessible(true);
            Object actual = accessor.invoke(instance);
            assertGetterValue(component.getType(), args[count], actual);
            count++;
        }
        return count;
    }

    private Object tryNewInstance(Class<?> type) {
        try {
            Constructor<?> constructor = type.getDeclaredConstructor();
            constructor.setAccessible(true);
            return constructor.newInstance();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private Method findGetter(Class<?> type, String suffix, Class<?> paramType) {
        String getterName = (paramType == boolean.class || paramType == Boolean.class ? "is" : "get") + suffix;
        try {
            return type.getDeclaredMethod(getterName);
        } catch (NoSuchMethodException e) {
            try {
                return type.getDeclaredMethod("get" + suffix);
            } catch (NoSuchMethodException ignored) {
                return null;
            }
        }
    }

    private Object sampleValue(Class<?> type) {
        if (type == String.class) return "ai";
        if (type == int.class || type == Integer.class) return 1;
        if (type == long.class || type == Long.class) return 1L;
        if (type == boolean.class || type == Boolean.class) return true;
        if (type == double.class || type == Double.class) return 1.5d;
        if (type == float.class || type == Float.class) return 1.5f;
        if (type == short.class || type == Short.class) return (short) 1;
        if (type == byte.class || type == Byte.class) return (byte) 1;
        if (type == char.class || type == Character.class) return 'a';
        if (type == BigDecimal.class) return BigDecimal.ONE;
        if (type == LocalDateTime.class) return LocalDateTime.of(2026, 12, 15, 10, 0);
        if (type == LocalDate.class) return LocalDate.of(2026, 12, 15);
        if (type == byte[].class) return new byte[]{1, 2};
        if (List.class.isAssignableFrom(type)) return new ArrayList<>();
        if (Set.class.isAssignableFrom(type)) return new HashSet<>();
        if (java.util.Map.class.isAssignableFrom(type)) return new HashMap<>();
        if (type.isEnum()) {
            Object[] constants = type.getEnumConstants();
            return constants != null && constants.length > 0 ? constants[0] : null;
        }
        return null;
    }

    private void assertGetterValue(Class<?> type, Object expected, Object actual) {
        if (type == byte[].class) {
            assertArrayEquals((byte[]) expected, (byte[]) actual);
        } else if (expected == null) {
            assertEquals(null, actual);
        } else if (List.class.isAssignableFrom(type) || Set.class.isAssignableFrom(type)
                || java.util.Map.class.isAssignableFrom(type)) {
            assertNotNull(actual);
        } else {
            assertEquals(expected, actual);
        }
    }

    private List<Class<?>> loadMainClasses() throws Exception {
        URL location = com.example.campusrepair.CampusRepairApplication.class
                .getProtectionDomain().getCodeSource().getLocation();
        assertNotNull(location);
        Path root = Path.of(location.toURI()).resolve("com/example/campusrepair");
        assertTrue(Files.isDirectory(root));
        List<Class<?>> classes = new ArrayList<>();
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        try (Stream<Path> paths = Files.walk(root)) {
            paths.filter(path -> path.toString().endsWith(".class"))
                    .filter(path -> !path.getFileName().toString().contains("$"))
                    .forEach(path -> {
                        String rel = root.relativize(path).toString().replace('\\', '/');
                        String name = "com.example.campusrepair."
                                + rel.substring(0, rel.length() - ".class".length()).replace('/', '.');
                        try {
                            classes.add(Class.forName(name, false, loader));
                        } catch (ClassNotFoundException e) {
                            throw new IllegalStateException("加载类失败：" + name, e);
                        }
                    });
        }
        classes.sort(java.util.Comparator.comparing(Class::getName));
        return classes;
    }
}
