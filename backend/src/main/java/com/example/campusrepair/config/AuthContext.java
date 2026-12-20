package com.example.campusrepair.config;

import com.example.campusrepair.security.LoginPrincipal;

import java.util.Set;

/**
 * 身份临时存放点
 * 当前登录用户上下文（线程绑定），请求结束时由拦截器清理。 */
public final class AuthContext {
    //请求线程 A 放入用户 A  请求线程 B 放入用户 B 二者不会互相覆盖
    private static final ThreadLocal<LoginPrincipal> PRINCIPAL = new ThreadLocal<>();
    //只提供静态方法 不希望别人调用 全部通过类名调用
    private AuthContext() {
    }
    //写入身份
    public static void set(LoginPrincipal principal) {
        PRINCIPAL.set(principal);
    }
    //读取身份
    public static LoginPrincipal principal() {
        return PRINCIPAL.get();
    }
    //以下是分别取得：用户 ID 用户名 当前会话ID
    public static Long userId() {
        LoginPrincipal principal = PRINCIPAL.get();
        return principal == null ? null : principal.userId();
    }

    public static String username() {
        LoginPrincipal principal = PRINCIPAL.get();
        return principal == null ? null : principal.username();
    }

    public static String sessionId() {
        LoginPrincipal principal = PRINCIPAL.get();
        return principal == null ? null : principal.sessionId();
    }

    public static Set<String> roles() {
        LoginPrincipal principal = PRINCIPAL.get();
        return principal == null ? Set.of() : principal.roles();
    }
    //读取角色和权限
    public static Set<String> permissions() {
        LoginPrincipal principal = PRINCIPAL.get();
        return principal == null ? Set.of() : principal.permissions();
    }
    //判断权限
    public static boolean hasPermission(String permission) {
        LoginPrincipal principal = PRINCIPAL.get();
        //不为空存在登录身份 `LoginPrincipal.hasPermission()` 返回 `true`
        return principal != null && principal.hasPermission(permission);
    }
    //请求结束清理 防止 Tomcat 线程复用时上一个人的身份串到下一个请求。
    public static void clear() {
        PRINCIPAL.remove();
    }
}