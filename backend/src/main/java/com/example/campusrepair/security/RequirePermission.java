package com.example.campusrepair.security;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 接口级权限标识。
 * 权限标签注解 贴在 Controller 方法或类上，声明 "调这个接口需要哪个权限码"。
 *
 * <p>拦截器读取该注解并查询当前用户的动态权限集合；只隐藏前端按钮而不加此注解，
 * 直接调用接口仍会越权，因此业务接口必须显式声明权限。</p>
 */
//注解能贴在 method方法上 type类上（类上表示该类所有接口共用这个权限）
@Target({ElementType.METHOD, ElementType.TYPE})
//注解要保留到运行时
@Retention(RetentionPolicy.RUNTIME)
//定义权限码
public @interface RequirePermission {
    /** permission.code，例如 order:create、system:user:role。 */
    String value();
}