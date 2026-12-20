package com.example.campusrepair.security;

import java.net.InetAddress;
import java.net.URI;

/** 外部 URL 安全校验：防止 SSRF 访问内网/回环/云元数据地址。 */
public final class SafeUrlValidator {

    private SafeUrlValidator() {
    }

    /**
     * 严格模式：用于用户可控 URL，禁止回环、内网、链路本地和云元数据地址。
     */
    public static URI validate(String rawUrl) {
        return validate(rawUrl, false);
    }

    /**
     * 配置端点模式：仅允许配置文件中受信任的出站地址（兼容本地模型代理使用 127.0.0.1），
     * 仍拒绝云元数据、内网、链路本地、组播等危险目标。
     */
    public static URI validateConfiguredEndpoint(String rawUrl) {
        return validate(rawUrl, true);
    }

    private static URI validate(String rawUrl, boolean allowLoopback) {
        try {
            URI uri = URI.create(rawUrl == null ? "" : rawUrl.trim());
            String scheme = uri.getScheme();
            if (scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) {
                throw new IllegalArgumentException("仅允许 http/https 地址");
            }
            String host = uri.getHost();
            if (host == null || host.isBlank()) {
                throw new IllegalArgumentException("URL 缺少主机名");
            }
            String lowerHost = host.toLowerCase();
            if (lowerHost.contains("metadata.google.internal")) {
                throw new IllegalArgumentException("禁止访问本地或云元数据地址");
            }
            if (!allowLoopback && (lowerHost.equals("localhost") || lowerHost.endsWith(".localhost"))) {
                throw new IllegalArgumentException("禁止访问本地或云元数据地址");
            }
            if (isBlockedLiteral(lowerHost, allowLoopback)) {
                throw new IllegalArgumentException("禁止访问内网/回环地址");
            }
            for (InetAddress address : InetAddress.getAllByName(host)) {
                if (address.isAnyLocalAddress() || address.isLinkLocalAddress()
                        || address.isSiteLocalAddress() || address.isMulticastAddress()) {
                    throw new IllegalArgumentException("禁止访问内网/回环地址");
                }
                if (!allowLoopback && address.isLoopbackAddress()) {
                    throw new IllegalArgumentException("禁止访问内网/回环地址");
                }
            }
            return uri;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("URL 校验失败: " + e.getMessage());
        }
    }

    private static boolean isBlockedLiteral(String host, boolean allowLoopback) {
        if (host.equals("169.254.169.254") || host.startsWith("10.")
                || host.startsWith("192.168.") || host.matches("^172\\.(1[6-9]|2\\d|3[0-1])\\..*")) {
            return true;
        }
        if (allowLoopback) {
            return host.equals("0.0.0.0");
        }
        return host.equals("0.0.0.0") || host.equals("127.0.0.1") || host.equals("::1")
                || host.equals("localhost") || host.endsWith(".localhost");
    }
}
