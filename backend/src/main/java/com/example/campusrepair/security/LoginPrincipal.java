package com.example.campusrepair.security;

import java.util.Set;

/** 当前请求的认证主体（是谁 拥有哪些权限），由拦截器在每次请求时实时加载。
 * 当前登录用户的身份对象 */
public record LoginPrincipal(
        Long userId,
        String username,
        String sessionId,
        Set<String> roles,//角色集合 拥有哪些角色码
        Set<String> permissions //拥有哪些权限码
) {
    public boolean hasPermission(String permission) {
        return permissions.contains("*:*") || permissions.contains(permission);
    }
}