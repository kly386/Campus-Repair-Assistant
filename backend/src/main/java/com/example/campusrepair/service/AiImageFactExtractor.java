package com.example.campusrepair.service;

import com.example.campusrepair.config.AiProperties;
import com.example.campusrepair.dto.OcrResult;
import com.example.campusrepair.dto.RepairImageFacts;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 第一阶段：图片事实提取
 *
 * @Description 将 OCR 文字 + 图片视觉观察拆成独立事实 JSON；
 *              只描述"看见什么"，不直接给故障类别/工单结论，减少第二阶段幻觉。
 * @Author 伍梦圆
 * @Date 2026-11-17
 * @Version 1.0
 */
@Service
public class AiImageFactExtractor {

    private static final String SYSTEM_PROMPT = """
            你是校园报修图片观察助手。只输出严格 JSON，不要 Markdown，不要解释。
            任务：从图片中提取可见事实，辅助报修分诊。只看“图片里真实可见的内容”。
            字段：repairRelated, visibleText, faultEvidence, deviceType, needManualConfirm, confidence, notes。
            规则：
            1. visibleText 只写图片中真实可见的文字（门牌/屏幕/标签/编号），没有就空串。
            2. faultEvidence 只写肉眼可见异常（漏水、水渍、破损、火花、烟雾、裂纹、脱落等）；看不见就空串。
            3. deviceType 只写可见设备/设施类型（空调/水龙头/灯/门锁等），不确定就空串。
            4. 绝不要用图片去证明运行状态故障：不制冷、不制热、没声音、断网等静态图无法确认时，不要猜。
            5. notes 最多1条简短说明；禁止输出 category/title/emergency/appointmentTime/OCR过程/risk/quality。
            """;

    private static final String USER_PROMPT = """
            文字描述（仅作上下文，不要被文字误导去猜图片看不见的故障）：%s
            图片类型标注：%s
            只返回JSON。
            """;

    private final AiClient aiClient;
    private final AiProperties aiProperties;
    private final ObjectMapper objectMapper;
    private final RepairImageOcrService ocrService;
    private final ImageDataUriSupport imageDataUriSupport;

    @Autowired
    public AiImageFactExtractor(AiClient aiClient,
                                AiProperties aiProperties,
                                ObjectMapper objectMapper,
                                RepairImageOcrService ocrService,
                                ImageDataUriSupport imageDataUriSupport) {
        this.aiClient = aiClient;
        this.aiProperties = aiProperties;
        this.objectMapper = objectMapper;
        this.ocrService = ocrService;
        this.imageDataUriSupport = imageDataUriSupport;
    }

    public AiImageFactExtractor(AiClient aiClient, AiProperties aiProperties, ObjectMapper objectMapper) {
        this(aiClient, aiProperties, objectMapper, null, new ImageDataUriSupport(aiProperties));
    }

    public AiImageFactExtractor(AiClient aiClient, AiProperties aiProperties, ObjectMapper objectMapper,
                                RepairImageOcrService ocrService) {
        this(aiClient, aiProperties, objectMapper, ocrService, new ImageDataUriSupport(aiProperties));
    }

    public RepairImageFacts extract(String text, List<MultipartFile> images) {
        return extract(text, images, List.of());
    }

    public RepairImageFacts extract(String text, List<MultipartFile> images, List<String> imageTypes) {
        // ??????????OCR??? + ????????????????????????/AI
        RepairImageFacts fallback = new RepairImageFacts();
        fallback.setImageTypes(normalizeTypes(imageTypes));
        if (images == null || images.isEmpty()) {
            fallback.getNotes().add("无图片，跳过视觉事实提取");
            return fallback;
        }

        OcrResult ocr = emptyOcr();
        fallback.setOcrText("");
        fallback.setOcrConfidence(0.0);
        fallback.setOcrEngine("");
        fallback.setOcrFailed(false);
        fallback.setRawOcrResponse("");

        List<String> uris = support().toDataUris(images);
        if (uris.isEmpty()) {
            addNote(fallback, "图片格式/大小不合规，视觉事实提取已跳过");
            fallback.setNeedManualConfirm(true);
            return fallback;
        }

        String prompt = String.format(USER_PROMPT,
                clean(text).isEmpty() ? "（无）" : cut(clean(text), 500),
                support().describeTypes(imageTypes));

        AiClient.ChatRequest request = new AiClient.ChatRequest(SYSTEM_PROMPT, prompt, uris, "repair_parse_image_facts");
        AiClient.ChatResponse response;
        try {
            response = aiClient.chat(request);
        } catch (Exception e) {
            fallback.setFailed(true);
            fallback.setNeedManualConfirm(true);
            return fallback;
        }

        String raw = response.content() == null ? "" : response.content();
        fallback.setVisionModel(response.model() == null ? "" : response.model());
        fallback.setRawVisionResponse(shorten(raw, 8000));
        fallback.setMock(response.mock());

        try {
            String json = extractJsonObject(raw);
            JsonNode root = objectMapper.readTree(json);
            String failure = extractFailureReason(root);
            if (!failure.isBlank()) {
                throw new IllegalStateException(failure);
            }
            RepairImageFacts parsed = objectMapper.readValue(json, RepairImageFacts.class);
            fallback.setRepairRelated(parsed.isRepairRelated());
            fallback.setFaultEvidence(clean(parsed.getFaultEvidence()));
            fallback.setDeviceType(clean(parsed.getDeviceType()));
            fallback.setConfidence(clamp(parsed.getConfidence()));
            fallback.setNeedManualConfirm(parsed.isNeedManualConfirm());
            for (String note : safe(parsed.getNotes())) {
                addNote(fallback, note);
            }
            fallback.setVisibleText(clean(parsed.getVisibleText()));
            if (!hasAnyFact(fallback) && fallback.getVisibleText().isEmpty()) {
                fallback.setNeedManualConfirm(true);
            }
            if (response.mock()) {
                fallback.setNeedManualConfirm(true);
            }
        } catch (Exception e) {
            fallback.setFailed(true);
            fallback.setNeedManualConfirm(true);
            fallback.setVisibleText("");
        }
        return fallback;
    }

    private ImageDataUriSupport support() {
        return imageDataUriSupport == null ? new ImageDataUriSupport(aiProperties) : imageDataUriSupport;
    }

    private OcrResult emptyOcr() {
        return OcrResult.builder()
                .text("")
                .confidence(0.0)
                .engine("disabled")
                .notes(List.of("OCR 服务未启用"))
                .build();
    }

    private String extractJsonObject(String raw) {
        if (raw == null) {
            return "{}";
        }
        String text = raw.trim();
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start >= 0 && end > start) {
            return text.substring(start, end + 1);
        }
        return "{}";
    }

    private String extractFailureReason(JsonNode root) {
        if (root == null) {
            return "";
        }
        JsonNode error = root.get("error");
        if (error != null && !error.isNull()) {
            String message = error.isTextual() ? error.asText() : error.path("message").asText("");
            return message.isBlank() ? "模型返回错误" : message;
        }
        return "";
    }


    private boolean hasAnyFact(RepairImageFacts facts) {
        return !clean(facts.getVisibleText()).isEmpty()
                || !clean(facts.getFaultEvidence()).isEmpty()
                || !clean(facts.getDeviceType()).isEmpty();
    }

    private Double clamp(Double value) {
        if (value == null || value < 0) {
            return 0.0;
        }
        return Math.min(value, 1.0);
    }

    private List<String> normalizeTypes(List<String> imageTypes) {
        List<String> result = new ArrayList<>();
        if (imageTypes == null) {
            return result;
        }
        for (String type : imageTypes) {
            String value = clean(type);
            if (!value.isEmpty() && !result.contains(value)) {
                result.add(value);
            }
        }
        return result;
    }

    private List<String> safe(List<String> notes) {
        return notes == null ? List.of() : notes;
    }

    private void addNote(RepairImageFacts facts, String note) {
        String value = clean(note);
        if (!value.isEmpty() && facts.getNotes().size() < 10) {
            facts.getNotes().add(value);
        }
    }

    private String clean(String value) {
        return value == null ? "" : value.trim();
    }

    private String cut(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }

    private String shorten(String value, int max) {
        String text = clean(value).replace("\r", " ");
        return text.length() <= max ? text : text.substring(0, max);
    }
}
