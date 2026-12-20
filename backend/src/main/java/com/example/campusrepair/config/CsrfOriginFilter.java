package com.example.campusrepair.config;

import com.example.campusrepair.dto.ApiResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;

/**
 * CSRF 纵深防御：Bearer Token 本身不会被浏览器自动携带，这里再对浏览器发起的
 * 状态修改请求校验 Origin/Referer 是否属于同源或 CORS 白名单。
 */
@Component
@RequiredArgsConstructor
public class CsrfOriginFilter extends OncePerRequestFilter {

    private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS", "TRACE");
    private static final AntPathMatcher PATH_MATCHER = new AntPathMatcher();

    private final ObjectMapper objectMapper;

    @Value("${app.cors.allowed-origins:}")
    private String allowedOriginsRaw;

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return !path.startsWith("/api/") || SAFE_METHODS.contains(request.getMethod().toUpperCase(Locale.ROOT));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String origin = trimTrailingSlash(request.getHeader("Origin"));
        String fetchSite = request.getHeader("Sec-Fetch-Site");
        if (origin == null && "cross-site".equalsIgnoreCase(fetchSite)) {
            reject(response);
            return;
        }
        if (origin != null && !isAllowedOrigin(origin, request)) {
            reject(response);
            return;
        }
        filterChain.doFilter(request, response);
    }

    private boolean isAllowedOrigin(String origin, HttpServletRequest request) {
        if (sameHost(origin, request.getHeader("Host"))) {
            return true;
        }
        if (allowedOriginsRaw == null || allowedOriginsRaw.isBlank()) {
            return false;
        }
        return Arrays.stream(allowedOriginsRaw.split(","))
                .map(String::trim)
                .filter(item -> !item.isBlank())
                .map(this::trimTrailingSlash)
                .anyMatch(pattern -> pattern.equalsIgnoreCase(origin)
                        || (pattern.contains("*") && PATH_MATCHER.match(pattern, origin)));
    }

    private boolean sameHost(String origin, String hostHeader) {
        if (hostHeader == null || hostHeader.isBlank()) {
            return false;
        }
        try {
            URI uri = URI.create(origin);
            return uri.getHost() != null && uri.getAuthority() != null
                    && uri.getAuthority().equalsIgnoreCase(hostHeader.trim());
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private String trimTrailingSlash(String value) {
        if (value == null) {
            return null;
        }
        String text = value.trim();
        while (text.endsWith("/")) {
            text = text.substring(0, text.length() - 1);
        }
        return text.isBlank() ? null : text;
    }

    private void reject(HttpServletResponse response) throws IOException {
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        objectMapper.writeValue(response.getWriter(), ApiResponse.error(403, "跨站请求被拒绝"));
    }
}
