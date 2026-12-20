package com.example.campusrepair.service;

import com.example.campusrepair.config.AiProperties;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Set;

@Component
@RequiredArgsConstructor
public class ImageDataUriSupport {

    public static final long MAX_IMAGE_BYTES = 10L * 1024 * 1024;
    public static final Set<String> ALLOWED_MIME_TYPES = Set.of("image/jpeg", "image/png", "image/webp");

    private static final Logger log = LoggerFactory.getLogger(ImageDataUriSupport.class);
    private static final Set<String> ALLOWED_EXTENSIONS = Set.of(".jpg", ".jpeg", ".png", ".webp");

    private final AiProperties aiProperties;

    public List<String> toDataUris(List<MultipartFile> images) {
        if (images == null || images.isEmpty()) {
            return List.of();
        }
        int limit = Math.max(0, aiProperties.getMaxImages());
        List<String> uris = new ArrayList<>();
        for (MultipartFile file : images) {
            if (uris.size() >= limit) {
                break;
            }
            if (file == null || file.isEmpty() || !isAllowedImage(file)) {
                continue;
            }
            if (file.getSize() > MAX_IMAGE_BYTES) {
                log.warn("跳过超大图片: {}", file.getOriginalFilename());
                continue;
            }
            try {
                String mime = normalizeMime(file);
                String base64 = Base64.getEncoder().encodeToString(file.getBytes());
                uris.add("data:" + mime + ";base64," + base64);
            } catch (IOException e) {
                log.warn("图片转 data URI 失败: {}", e.getMessage());
            }
        }
        return uris;
    }

    public boolean isAllowedImage(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            return false;
        }
        String contentType = file.getContentType();
        if (contentType != null && !contentType.isBlank()) {
            return ALLOWED_MIME_TYPES.contains(contentType.toLowerCase(Locale.ROOT));
        }
        String name = file.getOriginalFilename();
        if (name == null) {
            return false;
        }
        String lower = name.toLowerCase(Locale.ROOT);
        return ALLOWED_EXTENSIONS.stream().anyMatch(lower::endsWith);
    }

    public String normalizeMime(MultipartFile file) {
        String contentType = file.getContentType();
        if (contentType != null && ALLOWED_MIME_TYPES.contains(contentType.toLowerCase(Locale.ROOT))) {
            return contentType.toLowerCase(Locale.ROOT);
        }
        String name = file.getOriginalFilename() == null ? "" : file.getOriginalFilename().toLowerCase(Locale.ROOT);
        if (name.endsWith(".png")) {
            return "image/png";
        }
        if (name.endsWith(".webp")) {
            return "image/webp";
        }
        return "image/jpeg";
    }

    public String describeTypes(List<String> imageTypes) {
        if (imageTypes == null || imageTypes.isEmpty()) {
            return "未标注";
        }
        List<String> values = new ArrayList<>();
        for (String type : imageTypes) {
            if (type != null && !type.isBlank() && !values.contains(type)) {
                values.add(type);
            }
        }
        return values.isEmpty() ? "未标注" : String.join(" / ", values);
    }
}
