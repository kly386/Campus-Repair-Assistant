package com.example.campusrepair.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.Locale;

@Data
@Component
@ConfigurationProperties(prefix = "app.ai.callers")
public class AiCallerProperties {

    private CallerProfile ocr = new CallerProfile();
    private CallerProfile vision = new CallerProfile();
    private CallerProfile structure = new CallerProfile();

    public CallerProfile resolve(String caller) {
        if (caller == null || caller.isBlank()) {
            return new CallerProfile();
        }
        String name = caller.toLowerCase(Locale.ROOT);
        if (name.contains("ocr")) {
            return ocr == null ? new CallerProfile() : ocr;
        }
        if (name.contains("image") || name.contains("vision")) {
            return vision == null ? new CallerProfile() : vision;
        }
        if (name.contains("structure") || name.contains("parse")) {
            return structure == null ? new CallerProfile() : structure;
        }
        return new CallerProfile();
    }

    @Data
    public static class CallerProfile {
        private String model;
        private String baseUrl;
        private String apiKey;
        private Long timeoutMs;
        private Boolean mock;

        public boolean hasModel() {
            return model != null && !model.isBlank();
        }

        public boolean hasBaseUrl() {
            return baseUrl != null && !baseUrl.isBlank();
        }

        public boolean hasApiKey() {
            return apiKey != null && !apiKey.isBlank();
        }
    }
}
