package com.example.campusrepair.service;

import com.example.campusrepair.dto.OcrResult;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.util.ArrayList;
import java.util.List;

@Service
@RequiredArgsConstructor
public class RepairImageOcrService {

    private static final String SYSTEM_PROMPT = """
            你是 OCR 文字识别器。只输出严格 JSON，不要 Markdown，不要解释。
            字段：text(全部可见文字，无则空串)、confidence(0~1)、engine(识别引擎名)、failed(是否失败)、notes(字符串数组)。
            只转录图片中真实出现的文字，不要根据常识补字，不要推断故障，不要翻译。
            """;

    private static final String USER_PROMPT = """
            请逐张识别图片中的可见文字，按阅读顺序合并到 text。
            楼栋号、房间号、设备编号、屏幕报错、标签文字必须逐字保留。
            如果看不清或没有文字，text 返回空字符串并在 notes 中说明。
            """;

    private final AiClient aiClient;
    private final ObjectMapper objectMapper;
    private final ImageDataUriSupport imageDataUriSupport;

    public OcrResult extract(List<MultipartFile> images, List<String> imageTypes) {
        // OCR??????data URI???OCR?????/???????????
        List<String> uris = imageDataUriSupport.toDataUris(images);
        if (uris.isEmpty()) {
            return OcrResult.builder()
                    .text("")
                    .confidence(0.0)
                    .engine("none")
                    .failed(false)
                    .notes(List.of("无可用图片，跳过 OCR"))
                    .build();
        }

        String userText = USER_PROMPT + "\n图片类型标注：" + imageDataUriSupport.describeTypes(imageTypes);
        AiClient.ChatRequest request = new AiClient.ChatRequest(SYSTEM_PROMPT, userText, uris, "repair_parse_ocr");
        AiClient.ChatResponse response = aiClient.chat(request);
        String raw = response.content() == null ? "" : response.content();
        OcrResult.OcrResultBuilder builder = OcrResult.builder()
                .rawResponse(shorten(raw, 8000))
                .mock(response.mock())
                .engine(response.model() == null ? "ocr" : response.model());

        try {
            JsonNode root = objectMapper.readTree(raw);
            String text = firstText(root, "text", "ocrText", "visibleText", "visible_text");
            if (text.isBlank()) {
                text = joinLines(root.get("lines"));
            }
            builder.text(text.trim());
            builder.confidence(readConfidence(root.get("confidence")));
            String engine = firstText(root, "engine", "model");
            if (!engine.isBlank()) {
                builder.engine(engine);
            }
            builder.failed(root.path("failed").asBoolean(false));
            List<String> notes = readNotes(root.get("notes"));
            if (response.mock()) {
                notes.add("OCR 处于模拟模式，文字证据不作为强依据");
            }
            if (text.isBlank() && notes.isEmpty()) {
                notes.add("OCR 未识别到文字");
            }
            builder.notes(notes);
        } catch (Exception e) {
            builder.text("");
            builder.confidence(0.0);
            builder.failed(true);
            List<String> notes = new ArrayList<>();
            notes.add("OCR 结果解析失败，已降级为视觉事实提取");
            builder.notes(notes);
        }
        return builder.build();
    }

    private String firstText(JsonNode root, String... keys) {
        if (root == null) {
            return "";
        }
        for (String key : keys) {
            JsonNode node = root.get(key);
            if (node != null && !node.isNull()) {
                String value = node.asText("").trim();
                if (!value.isBlank()) {
                    return value;
                }
            }
        }
        return "";
    }

    private String joinLines(JsonNode lines) {
        if (lines == null || !lines.isArray()) {
            return "";
        }
        List<String> values = new ArrayList<>();
        for (JsonNode line : lines) {
            String value = line.isTextual() ? line.asText() : line.path("text").asText("");
            if (!value.isBlank()) {
                values.add(value.trim());
            }
        }
        return String.join("\n", values);
    }

    private Double readConfidence(JsonNode node) {
        if (node == null || node.isNull()) {
            return 0.0;
        }
        double value;
        try {
            value = node.isNumber() ? node.asDouble() : Double.parseDouble(node.asText("0").replace("%", "").trim());
        } catch (NumberFormatException e) {
            return 0.0;
        }
        if (value > 1 && value <= 100) {
            value = value / 100.0;
        }
        if (value < 0 || value > 1) {
            return 0.0;
        }
        return value;
    }

    private List<String> readNotes(JsonNode node) {
        List<String> notes = new ArrayList<>();
        if (node == null || node.isNull()) {
            return notes;
        }
        if (node.isArray()) {
            for (JsonNode item : node) {
                String value = item.asText("").trim();
                if (!value.isBlank()) {
                    notes.add(value);
                }
            }
            return notes;
        }
        String value = node.asText("").trim();
        if (!value.isBlank()) {
            notes.add(value);
        }
        return notes;
    }

    private String shorten(String value, int max) {
        if (value == null) {
            return "";
        }
        String text = value.replace("\r", " ");
        return text.length() <= max ? text : text.substring(0, max);
    }
}
