package com.example.campusrepair.service;

import com.example.campusrepair.entity.AiAttachment;
import com.example.campusrepair.repository.AiAttachmentRepository;
import com.example.campusrepair.security.SafeUrlValidator;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.TimeUnit;

@Slf4j
@Service
@RequiredArgsConstructor
public class AiMultimodalService {

    private final AiClient aiClient;
    private final AiAttachmentService aiAttachmentService;
    private final AiAttachmentRepository aiAttachmentRepository;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final RestTemplateBuilder restTemplateBuilder;

    @Value("${app.ai.asr.enabled:false}")
    private boolean asrEnabled;
    @Value("${app.ai.tts.enabled:false}")
    private boolean ttsEnabled;

    // ASR config (SiliconFlow SenseVoiceSmall, OpenAI-compatible /audio/transcriptions).
    @Value("${app.ai.asr.base-url:${SILICONFLOW_BASE_URL:https://api.siliconflow.cn/v1}}")
    private String asrBaseUrl;
    @Value("${app.ai.asr.api-key:${SILICONFLOW_API_KEY:}}")
    private String asrApiKey;
    @Value("${app.ai.asr.model:FunAudioLLM/SenseVoiceSmall}")
    private String asrModel;
    @Value("${app.ai.asr.language:zh}")
    private String asrLanguage;
    @Value("${app.ai.asr.timeout-ms:60000}")
    private long asrTimeoutMs;
    @Value("${app.ai.asr.max-bytes:10485760}")
    private long asrMaxBytes;

    // Vision model config (separate from text chat model). Defaults favor SiliconFlow Qwen3-VL.
    @Value("${app.ai.vision.api-key:${AI_VISION_API_KEY:${SILICONFLOW_API_KEY:${AI_API_KEY:}}}}")
    private String visionApiKey;
    @Value("${app.ai.vision.base-url:${AI_VISION_BASE_URL:${SILICONFLOW_BASE_URL:https://api.siliconflow.cn/v1}}}")
    private String visionBaseUrl;
    @Value("${app.ai.vision.model:${AI_VISION_MODEL:Qwen/Qwen3-VL-32B-Instruct}}")
    private String visionModel;
    @Value("${app.ai.vision.timeout-ms:${AI_VISION_TIMEOUT_MS:60000}}")
    private long visionTimeoutMs;
    @Value("${app.ai.vision.mock:${AI_VISION_MOCK:false}}")
    private boolean visionMock;

    public Map<String, Object> analyzeImage(Long userId, Long attachmentId, String question) {
        AiAttachment att = aiAttachmentService.getOwnedAttachment(userId, attachmentId);
        String type = att.getMimeType() == null ? "" : att.getMimeType().toLowerCase();
        if (!type.startsWith("image/")) {
            throw new IllegalArgumentException("该附件不是图片，无法识别");
        }

        String dataUri = toDataUri(userId, att);
        String system = "你是校园宿舍维修助手，请根据学生上传的图片判断内容。首先判断图片是否与宿舍设施报修相关（repairRelated）。"
                + "只有图片清楚显示宿舍设施（门锁、水电、家具、电器、网络等）且能看出故障时，repairRelated 才为 true；"
                + "医学影像、人物、文件、食物、风景、表情包等与宿舍设施无关的内容，repairRelated 必须为 false，"
                + "此时 deviceType 填“非报修图片”，visibleIssue 客观描述图片实际内容，绝对不要硬套宿舍设备故障。"
                + "只输出 JSON，不要多余文字，字段包括：repairRelated(布尔), summary, deviceType, visibleIssue, "
                + "riskLevel(LOW|MEDIUM|HIGH), suggestions(字符串数组), needManualConfirm(布尔)。";
        String userText = "学生描述：" + (question == null || question.isBlank() ? "仅根据图片判断可能的问题。" : question)
                + "\n请先判断是否属于宿舍设施报修，再只返回 JSON。";
        try {
            VisionChatResponse resp = visionChat(system, userText, List.of(dataUri));
            String content = resp == null ? "" : String.valueOf(resp.content());
            boolean mock = resp != null && resp.mock();
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("attachmentId", attachmentId);
            result.put("mock", mock);
            result.put("analysisText", content);
            result.put("structured", tryParseJson(content));
            result.put("analyzedAt", LocalDateTime.now().toString());
            // Schema has no meta_json column; keep result ephemeral/log-only for compatibility.
            log.info("vision analysis done attachmentId={} mock={} userId={}", attachmentId, mock, userId);
            return result;
        } catch (Exception e) {
            log.warn("vision analyze failed: {}", e.getMessage());
            Map<String, Object> fallback = new LinkedHashMap<>();
            fallback.put("attachmentId", attachmentId);
            fallback.put("mock", true);
            fallback.put("error", e.getMessage());
            fallback.put("structured", Map.of(
                    "repairRelated", true,
                    "summary", "图片识别暂时不可用，请根据文字描述补充设备与故障现象。",
                    "deviceType", "未知",
                    "visibleIssue", "无法识别",
                    "riskLevel", "MEDIUM",
                    "suggestions", List.of("请补充设备类型和故障现象", "如涉及用电/漏水/异味请先断电关阀并报修"),
                    "needManualConfirm", true
            ));
            return fallback;
        }
    }

    /** 图片分析结果：context 用于提示词/检索，nonRepair 表示图片与宿舍报修无关。 */
    public record ImageInsight(String context, boolean nonRepair, String reason) {
        public boolean hasContext() {
            return context != null && !context.isBlank();
        }
    }

    /**
     * Build a compact text summary from image attachments for diagnosis/retrieval.
     * Never throws; failures degrade to an empty insight so text diagnosis still works.
     */
    public ImageInsight inspectImagesForDiagnosis(Long userId, List<Long> attachmentIds, String question) {
        if (userId == null || attachmentIds == null || attachmentIds.isEmpty()) {
            return new ImageInsight("", false, "");
        }
        StringBuilder sb = new StringBuilder();
        int used = 0;
        boolean nonRepair = false;
        String reason = "";
        for (Long attachmentId : attachmentIds) {
            if (attachmentId == null) continue;
            try {
                AiAttachment att = aiAttachmentService.getOwnedAttachment(userId, attachmentId);
                String mime = att.getMimeType() == null ? "" : att.getMimeType().toLowerCase();
                if (!mime.startsWith("image/")) continue;
                Map<String, Object> analysis = analyzeImage(userId, attachmentId, question);
                Map<?, ?> map = analysis.get("structured") instanceof Map<?, ?> m ? m : null;
                if (map != null) {
                    String summary = str(map.get("summary"));
                    String deviceType = str(map.get("deviceType"));
                    String visibleIssue = str(map.get("visibleIssue"));
                    String riskLevel = str(map.get("riskLevel"));
                    String suggestions = formatSuggestions(map.get("suggestions"));
                    if (isNonRepairImage(map)) {
                        nonRepair = true;
                        if (reason.isBlank()) {
                            reason = firstNonBlank(visibleIssue, summary, deviceType);
                        }
                    }
                    if (used++ > 0) sb.append("\n");
                    sb.append("图片").append(used).append("：");
                    if (!deviceType.isBlank()) sb.append("设备：").append(deviceType).append("；");
                    if (!visibleIssue.isBlank()) sb.append("可见问题：").append(visibleIssue).append("；");
                    if (!riskLevel.isBlank()) sb.append("风险：").append(riskLevel).append("；");
                    if (!summary.isBlank()) sb.append("摘要：").append(summary).append("；");
                    if (!suggestions.isBlank()) sb.append("建议：").append(suggestions);
                } else {
                    String text = str(analysis.get("analysisText"));
                    if (!text.isBlank()) {
                        if (used++ > 0) sb.append("\n");
                        sb.append("图片").append(used).append("：").append(trimTo(text, 300));
                    }
                }
                if (used >= 3) break; // keep prompt bounded
            } catch (Exception e) {
                log.warn("skip image context attachmentId={} reason={}", attachmentId, e.getMessage());
            }
        }
        if (used == 0) return new ImageInsight("", false, "");
        String header = nonRepair ? "【图片识别：非报修】" : "【图片识别】";
        return new ImageInsight(header + sb, nonRepair, reason.trim());
    }

    /** Backward-compatible string form. */
    public String buildImageContextForDiagnosis(Long userId, List<Long> attachmentIds, String question) {
        return inspectImagesForDiagnosis(userId, attachmentIds, question).context();
    }

    /** 判断视觉结构化结果是否明确属于“非报修”内容。 */
    public boolean isNonRepairImage(Map<?, ?> structured) {
        if (structured == null) return false;
        Object flag = structured.get("repairRelated");
        if (flag instanceof Boolean b) return !b;
        if (flag instanceof String s && "false".equalsIgnoreCase(s.trim())) return true;
        String text = (str(structured.get("deviceType")) + " " + str(structured.get("visibleIssue"))
                + " " + str(structured.get("summary"))).toLowerCase(Locale.ROOT);
        if (text.contains("非报修") || text.contains("与报修无关") || text.contains("不属于宿舍")) return true;
        return containsAny(text, NON_REPAIR_KEYWORDS);
    }

    /** 从已生成的图片上下文中提取一句原因，用于非报修回复。 */
    public String imageReasonFromContext(String context) {
        if (context == null || context.isBlank()) return "";
        for (String key : List.of("可见问题：", "摘要：", "设备：")) {
            int i = context.indexOf(key);
            if (i < 0) continue;
            int start = i + key.length();
            int end = context.indexOf('；', start);
            if (end < 0) end = context.indexOf('\n', start);
            if (end < 0) end = Math.min(context.length(), start + 80);
            String value = context.substring(start, Math.min(end, context.length())).trim();
            if (!value.isBlank() && !"非报修图片".equals(value)) return value;
        }
        return "";
    }

    /** 非报修图片的固定回复：不检索知识库，也不硬套宿舍故障。 */
    public String nonRepairReply(String reason) {
        String desc = reason == null ? "" : trimTo(reason, 60);
        while (!desc.isEmpty() && "，,；;。.、".contains(desc.substring(desc.length() - 1))) {
            desc = desc.substring(0, desc.length() - 1).trim();
        }
        String detail = desc.isEmpty() ? "" : "（" + desc + "）";
        return "这张图片看起来不属于宿舍设施报修范围" + detail + "，我就不按宿舍设备故障来猜了。"
                + "要是宿舍里有东西坏了，麻烦拍坏掉的那件设备，再说一下是什么设备、具体什么现象；"
                + "如果是身体不舒服，建议直接咨询医生。";
    }

    private static final List<String> NON_REPAIR_KEYWORDS = List.of(
            "x光", "x-ray", "xray", "胸片", "胸透", "ct片", "ct检查", "ct影像",
            "核磁", "mri", "b超", "超声", "医学影像", "病历", "化验单", "检验单",
            "体检报告", "诊断报告", "处方", "自拍", "人像", "风景照", "表情包",
            "动漫", "游戏画面", "美食");

    private boolean containsAny(String text, List<String> words) {
        if (text == null || text.isBlank()) return false;
        for (String word : words) {
            if (word != null && !word.isBlank() && text.contains(word)) return true;
        }
        return false;
    }

    private String firstNonBlank(String... values) {
        if (values == null) return "";
        for (String value : values) {
            if (value != null && !value.isBlank()) return value;
        }
        return "";
    }

    public Map<String, Object> saveAnnotations(Long userId, Long attachmentId, Map<String, Object> payload) {
        // No annotation column in ai_attachment schema; accept and echo back (fail-safe/no schema change).
        aiAttachmentService.getOwnedAttachment(userId, attachmentId);
        return Map.of("ok", true, "attachmentId", attachmentId, "annotations", payload == null ? Map.of() : payload,
                "message", "当前版本未持久化标注（无标注字段）；已接收请求。");
    }

    public Map<String, Object> transcribeAudio(Long userId, MultipartFile file) {
        if (file == null || file.isEmpty()) throw new IllegalArgumentException("上传音频不能为空");
        String safeName = com.example.campusrepair.security.FileSecurityValidator.validate(file);

        // Archive the recording when storage is available; never let storage failure block transcription.
        AiAttachment att = null;
        try {
            att = aiAttachmentService.upload(userId, file);
        } catch (Exception e) {
            log.warn("asr archive upload skipped userId={} reason={}", userId, e.getMessage());
        }

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("attachmentId", att == null ? null : att.getId());
        res.put("filename", att == null ? file.getOriginalFilename() : att.getOriginalFilename());
        res.put("asrEnabled", asrEnabled);

        if (!asrEnabled) {
            return asrFallback(res, "语音转写暂未开启，已保存语音，可直接用文字描述问题。");
        }
        if (!StringUtils.hasText(asrApiKey)) {
            return asrFallback(res, "语音转写服务还没配置好，先用文字描述问题也可以。");
        }
        long maxBytes = asrMaxBytes > 0 ? asrMaxBytes : 10 * 1024 * 1024;
        if (file.getSize() > maxBytes) {
            return asrFallback(res, "这段语音有点长，麻烦控制在一分钟内再说一次，或者直接用文字描述。");
        }

        try {
            String text = callAsr(file, safeName);
            if (!StringUtils.hasText(text)) {
                res.put("text", "");
                res.put("supported", true);
                res.put("mock", false);
                res.put("message", "没太听清，麻烦再说一次，或者直接打字也可以。");
                return res;
            }
            res.put("text", text.trim());
            res.put("supported", true);
            res.put("mock", false);
            res.put("message", "语音已转成文字，确认没问题再发送。");
            return res;
        } catch (Exception e) {
            String detail = e.getMessage();
            if (e instanceof org.springframework.web.client.HttpStatusCodeException hsce) {
                detail = hsce.getStatusCode() + " " + hsce.getResponseBodyAsString();
            }
            log.warn("asr transcribe failed attachmentId={} reason={}", res.get("attachmentId"), detail);
            return asrFallback(res, "语音转写暂时不可用，已保存语音；可以再试一次或直接用文字描述。");
        }
    }

    private Map<String, Object> asrFallback(Map<String, Object> res, String message) {
        res.put("text", "");
        res.put("supported", false);
        res.put("mock", false);
        res.put("message", message);
        return res;
    }

    private String callAsr(MultipartFile file, String validatedName) throws Exception {
        RestTemplate rt = restTemplateBuilder
                .setConnectTimeout(Duration.ofSeconds(5))
                .setReadTimeout(Duration.ofMillis(Math.max(5000, asrTimeoutMs)))
                .build();

        String filename = StringUtils.hasText(validatedName) ? validatedName : "voice.webm";
        filename = filename.replaceAll("[\"\\r\\n]", "_");
        String contentType = StringUtils.hasText(file.getContentType()) ? file.getContentType() : "audio/webm";

        // Build the multipart body by hand so the request matches curl exactly
        // (Spring's streamed multipart gets rejected by the upstream with an empty 500).
        String boundary = "----campusAsr" + UUID.randomUUID().toString().replace("-", "");
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        writeTextPart(bos, boundary, "model", asrModel);
        if (StringUtils.hasText(asrLanguage)) {
            writeTextPart(bos, boundary, "language", asrLanguage.trim());
        }
        String fileHeader = "--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"file\"; filename=\"" + filename + "\"\r\n"
                + "Content-Type: " + contentType + "\r\n\r\n";
        bos.write(fileHeader.getBytes(StandardCharsets.UTF_8));
        bos.write(file.getBytes());
        bos.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        byte[] body = bos.toByteArray();

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType("multipart/form-data; boundary=" + boundary));
        headers.setContentLength(body.length);
        headers.setBearerAuth(asrApiKey.trim());
        HttpEntity<byte[]> entity = new HttpEntity<>(body, headers);

        String endpoint = SafeUrlValidator.validateConfiguredEndpoint(
                normalizeBaseUrl(asrBaseUrl) + "/audio/transcriptions").toString();
        String raw = rt.postForObject(endpoint, entity, String.class);
        JsonNode json = objectMapper.readTree(raw);
        return json.path("text").asText("");
    }

    private void writeTextPart(ByteArrayOutputStream bos, String boundary, String name, String value) throws IOException {
        String part = "--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"" + name + "\"\r\n\r\n"
                + value + "\r\n";
        bos.write(part.getBytes(StandardCharsets.UTF_8));
    }

    public Map<String, Object> ttsStatus() {
        return Map.of("enabled", ttsEnabled, "message", ttsEnabled ? "TTS 已启用（当前为占位状态）" : "TTS 未启用（app.ai.tts.enabled=false）");
    }

    public Map<String, Object> extractVideoKeyframes(Long userId, MultipartFile file) {
        if (file == null || file.isEmpty()) throw new IllegalArgumentException("上传视频不能为空");
        AiAttachment att = aiAttachmentService.upload(userId, file);
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("attachmentId", att.getId());
        res.put("filename", att.getOriginalFilename());
        res.put("supported", false);
        res.put("frames", List.of());
        res.put("message", "当前版本未接入视频关键帧抽取（需要 ffmpeg/媒体处理管线）。");
        try {
            Process p = new ProcessBuilder("ffmpeg", "-version").redirectErrorStream(true).start();
            boolean finished = p.waitFor(3, TimeUnit.SECONDS);
            if (!finished) {
                p.destroyForcibly();
                res.put("ffmpegAvailable", false);
                res.put("message", "检测 ffmpeg 超时，已跳过关键帧抽取。");
                return res;
            }
            int code = p.exitValue();
            if (code == 0) {
                res.put("ffmpegAvailable", true);
                res.put("message", "检测到 ffmpeg，但当前版本尚未实现自动关键帧抽取。");
            } else {
                res.put("ffmpegAvailable", false);
            }
        } catch (Exception ignored) {
            res.put("ffmpegAvailable", false);
        }
        return res;
    }

    private VisionChatResponse visionChat(String systemPrompt, String userText, List<String> imageDataUris) throws Exception {
        if (visionMock || visionApiKey == null || visionApiKey.isBlank()) {
            return new VisionChatResponse(mockVisionJson(userText), true);
        }
        RestTemplate rt = restTemplateBuilder
                .setConnectTimeout(Duration.ofSeconds(5))
                .setReadTimeout(Duration.ofMillis(Math.max(5000, visionTimeoutMs)))
                .build();

        ObjectNode body = objectMapper.createObjectNode();
        body.put("model", visionModel);
        body.put("temperature", 0.1);
        ArrayNode messages = body.putArray("messages");
        ObjectNode system = messages.addObject();
        system.put("role", "system");
        system.put("content", systemPrompt);
        ObjectNode user = messages.addObject();
        user.put("role", "user");
        ArrayNode parts = user.putArray("content");
        ObjectNode textPart = parts.addObject();
        textPart.put("type", "text");
        textPart.put("text", userText);
        if (imageDataUris != null) {
            for (String dataUri : imageDataUris) {
                if (dataUri == null || dataUri.isBlank()) continue;
                ObjectNode imagePart = parts.addObject();
                imagePart.put("type", "image_url");
                imagePart.putObject("image_url").put("url", dataUri);
            }
        }

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(visionApiKey.trim());
        HttpEntity<String> entity = new HttpEntity<>(objectMapper.writeValueAsString(body), headers);
        String endpoint = SafeUrlValidator.validateConfiguredEndpoint(
                normalizeBaseUrl(visionBaseUrl) + "/chat/completions").toString();
        String raw = rt.postForObject(endpoint, entity, String.class);
        JsonNode json = objectMapper.readTree(raw);
        String content = json.path("choices").path(0).path("message").path("content").asText(null);
        if (!StringUtils.hasText(content)) {
            throw new IllegalStateException("vision model returned empty content");
        }
        return new VisionChatResponse(content, false);
    }

    private String mockVisionJson(String userText) {
        String text = userText == null ? "" : userText;
        String device = "未知";
        if (text.contains("空调") || text.contains("外机") || text.contains("冷气")) device = "空调";
        else if (text.contains("热水器") || text.contains("热水")) device = "热水器";
        else if (text.contains("灯") || text.contains("照明") || text.contains("灯泡")) device = "灯/照明";
        else if (text.contains("门") || text.contains("锁")) device = "门锁";
        else if (text.contains("水管") || text.contains("漏水")) device = "水管漏水";
        return "{\"repairRelated\":true," +
                "\"summary\":\"图片识别为 mock 结果，仅供参考。\"," +
                "\"deviceType\":\"" + device + "\"," +
                "\"visibleIssue\":\"未配置视觉 API，无法识别图片内容。\"," +
                "\"riskLevel\":\"MEDIUM\"," +
                "\"suggestions\":[\"请补充设备类型和故障现象\",\"如涉及用电/漏水/异味请先断电关阀并报修\"]," +
                "\"needManualConfirm\":true}";
    }

    private String normalizeBaseUrl(String baseUrl) {
        String b = baseUrl == null ? "" : baseUrl.trim();
        while (b.endsWith("/")) b = b.substring(0, b.length() - 1);
        return b;
    }

    private String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }

    private String trimTo(String s, int max) {
        if (s == null) return "";
        String t = s.trim();
        return t.length() <= max ? t : t.substring(0, max);
    }

    private String formatSuggestions(Object o) {
        if (o instanceof List<?> list) {
            List<String> items = new ArrayList<>();
            for (Object it : list) {
                String v = str(it);
                if (!v.isBlank()) items.add(v);
                if (items.size() >= 3) break;
            }
            return String.join("、", items);
        }
        return str(o);
    }

    private record VisionChatResponse(String content, boolean mock) {}

    private String toDataUri(Long userId, AiAttachment att) {
        try {
            byte[] bytes = aiAttachmentService.getObjectBytes(userId, att.getId());
            String mime = att.getMimeType() == null || att.getMimeType().isBlank() ? "image/jpeg" : att.getMimeType();
            return "data:" + mime + ";base64," + Base64.getEncoder().encodeToString(bytes);
        } catch (Exception e) {
            throw new IllegalStateException("读取附件失败: " + e.getMessage(), e);
        }
    }

    private Object tryParseJson(String content) {
        if (content == null) return null;
        String t = content.trim();
        try {
            if (t.startsWith("{")) return objectMapper.readValue(t, Map.class);
            int i = t.indexOf('{');
            int j = t.lastIndexOf('}');
            if (i >= 0 && j > i) return objectMapper.readValue(t.substring(i, j + 1), Map.class);
        } catch (Exception ignored) {
        }
        return null;
    }
}
