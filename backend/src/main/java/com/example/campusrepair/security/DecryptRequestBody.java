package com.example.campusrepair.security;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 自定义注解
 * 标注在 @RequestBody 参数上：若请求体是加密信封
 * { "cipherText": "...", "iv": "...", "timestamp": 123 }，
 * 先解密成原始 JSON，再交给 Spring 反序列化和 @Valid 校验。
 * 普通明文 JSON 请求保持兼容，不受影响。
 */
//规定标签贴在哪里
@Target({ElementType.METHOD, ElementType.PARAMETER, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
//申明了一个注解类型（自定义了注解类型）
public @interface DecryptRequestBody {
}
