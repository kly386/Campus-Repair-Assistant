package com.example.campusrepair.security;

import java.net.InetAddress;
import java.net.URI;

/** 外部 URL 安全校验：防止 SSRF 访问内网/回环/云元数据地址。 */
public final class SafeUrlValidator {

    private SafeUrlValidator() {
    }

    public static URI validate(String rawUrl) {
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
            if (lowerHost.equals("localhost") || lowerHost.endsWith(".localhost")
                    || lowerHost.contains("metadata.google.internal")) {
                throw new IllegalArgumentException("禁止访问本地或云元数据地址");
            }
            if (isBlockedLiteral(lowerHost)) {
                throw new IllegalArgumentException("禁止访问内网/回环地址");
            }
            for (InetAddress address : InetAddress.getAllByName(host)) {
                if (address.isAnyLocalAddress() || address.isLoopbackAddress()
                        || address.isLinkLocalAddress() || address.isSiteLocalAddress()
                        || address.isMulticastAddress()) {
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

    private static boolean isBlockedLiteral(String host) {
        return host.equals("0.0.0.0") || host.equals("127.0.0.1") || host.equals("::1")
                || host.equals("169.254.169.254") || host.startsWith("10.")
                || host.startsWith("192.168.") || host.matches("^172\\.(1[6-9]|2\\d|3[0-1])\\..*");
    }
}
