package com.example.campusrepair.service.impl;

import com.example.campusrepair.config.AuthContext;
import com.example.campusrepair.dto.ParseFieldEvidence;
import com.example.campusrepair.dto.RepairImageFacts;
import com.example.campusrepair.dto.RepairParseResult;
import com.example.campusrepair.service.AiClient;
import com.example.campusrepair.service.AiImageFactExtractor;
import com.example.campusrepair.service.AiParseLogService;
import com.example.campusrepair.service.AiRepairParseService;
import com.example.campusrepair.service.ImageDataUriSupport;
import com.example.campusrepair.service.RepairParseRuleEngine;
import com.example.campusrepair.service.RepairRagEvidenceService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 智能报修解析服务实现（图片事实 + 规则 + 结构化 三段式）
 *
 * @Description 完整解析链：
 *              1. 图片先 OCR，再由 VLM 只输出"看到了什么"；
 *              2. 本地规则抽取楼栋/房间/紧急度/预约时间并查库校验分类；
 *              3. 结构化模型在规则与相似案例约束下输出严格 JSON；
 *              4. 冲突检测 + 字段证据 + 低置信强制确认 + 全链路日志。
 *              任一 AI 阶段失败都会降级，不阻断用户提交。
 * @Author 伍梦圆
 * @Date 2026-11-17
 * @Version 1.0
 */
@Service
public class AiRepairParseServiceImpl implements AiRepairParseService {

    private static final String CATEGORY_SQL = "SELECT id, name, code FROM repair_category WHERE deleted = 0 ORDER BY id";

    private static final String STRUCTURE_SYSTEM_PROMPT = """
            你是校园报修工单摘要助手。只输出严格 JSON，不要 Markdown，不要解释，不要代码块。
            JSON字段（全部必需）：title, summary, confidence, need_manual_confirm。
            规则：
            1. title 是简短工单标题（≤20字）。
            2. summary 是一句话结论（≤50字），供学生核对，不要包含楼栋/房间/时间/类别编码。
            3. confidence 是 0~1 小数。
            4. 文字描述是主证据；图片只是辅证据，不能用于证明“不制冷/没声音/断网”等运行状态。
            5. 禁止输出分类/紧急度/楼栋/房间/预约时间，这些由本地规则决定。
            """;

    private final AiClient aiClient;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final RepairParseRuleEngine ruleEngine;
    private final AiImageFactExtractor imageFactExtractor;
    private final RepairRagEvidenceService ragEvidenceService;
    private final AiParseLogService parseLogService;

    @Autowired
    public AiRepairParseServiceImpl(AiClient aiClient,
                                    JdbcTemplate jdbcTemplate,
                                    ObjectMapper objectMapper,
                                    RepairParseRuleEngine ruleEngine,
                                    AiImageFactExtractor imageFactExtractor,
                                    RepairRagEvidenceService ragEvidenceService,
                                    AiParseLogService parseLogService) {
        this.aiClient = aiClient;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.ruleEngine = ruleEngine;
        this.imageFactExtractor = imageFactExtractor;
        this.ragEvidenceService = ragEvidenceService;
        this.parseLogService = parseLogService;
    }

    public AiRepairParseServiceImpl(AiClient aiClient,
                                    JdbcTemplate jdbcTemplate,
                                    ObjectMapper objectMapper,
                                    RepairParseRuleEngine ruleEngine,
                                    AiImageFactExtractor imageFactExtractor) {
        this(aiClient, jdbcTemplate, objectMapper, ruleEngine, imageFactExtractor, null, null);
    }

    @Override
    public RepairParseResult parse(String text, List<MultipartFile> images) {
        return parse(text, images, List.of());
    }

    @Override
    public RepairParseResult parse(String text, List<MultipartFile> images, List<String> imageTypes) {
        // 1) 初始化本次解析上下文：parseId用于追溯，degraded/mock用于标记兜底状态
        long start = System.currentTimeMillis();
        String parseId = UUID.randomUUID().toString();
        List<String> notes = new ArrayList<>();
        List<String> models = new ArrayList<>();
        StringBuilder rawRequest = new StringBuilder();
        StringBuilder rawResponse = new StringBuilder();
        boolean degraded = false;
        boolean anyMock = false;
        RepairParseResult result = new RepairParseResult();
        result.setParseId(parseId);

        try {
            if ((text == null || text.isBlank()) && (images == null || images.isEmpty())) {
                throw new IllegalArgumentException("报修描述和图片至少提供一项");
            }
            // 2) 图片预校验：不合法则丢弃图片继续走文字解析，不阻断主流程
            try {
                validateImages(images);
            } catch (IllegalArgumentException e) {
                images = List.of();
                degraded = true;
                addNote(notes, "图片校验失败：" + e.getMessage());
            }

            // 3) 图片事实提取：OCR+视觉模型只产出“看见了什么”，失败则降级
            RepairImageFacts facts = extractFacts(text, images, imageTypes, notes);
            if (facts == null) {
                facts = new RepairImageFacts();
            }
            anyMock = facts.isMock();
            if (facts.isFailed()) {
                degraded = true;
                addNote(notes, "图片识别失败，已按文字规则解析");
            }
            if (!clean(facts.getOcrEngine()).isEmpty()) {
                addModel(models, facts.getOcrEngine());
            }
            if (!clean(facts.getVisionModel()).isEmpty()) {
                addModel(models, facts.getVisionModel());
            }
            append(rawResponse, "OCR：", facts.getRawOcrResponse());
            append(rawResponse, "VISION：", facts.getRawVisionResponse());

            // 4) 规则引擎抽硬字段，并把分类码映射到数据库分类记录
            RepairParseRuleEngine.RuleOutcome rules = ruleEngine.analyze(text, facts);
            List<Map<String, Object>> categories = loadCategories();
            Map<String, Object> categoryRow = ruleEngine.matchCategory(rules.getCategoryCode(), categories);
            if (categoryRow == null) {
                String fallbackCode = clean(rules.getCategoryCode());
                if (fallbackCode.isEmpty()) {
                    fallbackCode = "OTHER";
                }
                categoryRow = categoryRow(fallbackCode, defaultCategoryName(fallbackCode), defaultCategoryId(fallbackCode));
            }
            String categoryCode = value(categoryRow.get("code"));
            String categoryName = value(categoryRow.get("name"));
            Long categoryId = toLong(categoryRow.get("id"));

            List<String> similarCases = List.of();
            result.setSimilarCases(similarCases);

            // 5) 结构化模型只补标题/摘要等软字段；失败时保留规则结果
            JsonNode root = null;
            boolean structureFailed = false;
            String userPrompt = buildUserPrompt(text, facts, rules);
            rawRequest.append("输入文本：").append(cut(clean(text), 1200)).append('\n');
            rawRequest.append("摘要提示：").append(cut(userPrompt, 2000));
            try {
                AiClient.ChatRequest request = new AiClient.ChatRequest(
                        STRUCTURE_SYSTEM_PROMPT, userPrompt, List.of(), "repair_parse_structure");
                AiClient.ChatResponse response = aiClient.chat(request);
                anyMock = anyMock || response.mock();
                addModel(models, response.model());
                String content = response.content() == null ? "" : response.content();
                append(rawResponse, "STRUCTURE：", content);
                root = objectMapper.readTree(extractJsonObject(content));
                if (root.hasNonNull("error")) {
                    throw new IllegalStateException("模型返回错误");
                }
            } catch (Exception e) {
                structureFailed = true;
                degraded = true;
                addNote(notes, "AI 摘要生成失败，已按规则结果返回");
            }
            String building = clean(rules.getBuilding());
            String room = clean(rules.getRoom());
            String appointment = clean(rules.getAppointmentTime());
            String emergency = normalizeEmergency(rules.getEmergencyLevel());

            String title = root == null ? "" : firstText(root, "title", "suggestedTitle");
            if (title.isEmpty()) {
                title = deriveTitle(text, facts, categoryName);
            }
            String summary = root == null ? "" : firstText(root, "summary", "conclusion");
            if (summary.isEmpty()) {
                summary = buildSummary(title, categoryName, emergency, building, room);
            }

            // 6) 置信度与人工确认策略：低置信/缺字段/降级/模型不确定时强制确认
            Double modelConfidence = root == null ? null : readConfidence(root.get("confidence"));
            boolean modelNeedConfirm = root != null && (root.path("need_manual_confirm").asBoolean(false)
                    || root.path("needConfirm").asBoolean(false));
            double confidence = calculateConfidence(ruleConfidence(rules), modelConfidence, facts, degraded);
            if (anyMock) {
                confidence = Math.min(confidence, 0.45);
            }
            boolean ruleNeedConfirm = rules.getEvidence().values().stream().anyMatch(ParseFieldEvidence::isNeedConfirm);
            if (structureFailed || degraded || modelNeedConfirm || ruleNeedConfirm || facts.isNeedManualConfirm()
                    || facts.isFailed() || confidence < 0.65 || building.isEmpty() || room.isEmpty()) {
                result.setNeedConfirm(true);
            }
            if (structureFailed || facts.isFailed() || anyMock) {
                addNote(notes, "建议人工确认后提交，可避免分类或位置偏差");
            }
            result.setTitle(cut(title, 50));
            result.setSummary(cut(summary, 60));
            result.setCategoryCode(categoryCode.isEmpty() ? "OTHER" : categoryCode);
            result.setCategoryId(categoryId);
            result.setCategoryName(categoryName.isEmpty() ? "其他报修" : categoryName);
            result.setBuilding(building);
            result.setRoom(room);
            result.setEmergencyLevel(emergency.isEmpty() ? "NORMAL" : emergency);
            result.setAppointmentTime(appointment);
            result.setConfidence(round(confidence));
            result.setImageFacts(facts);
            result.setMock(anyMock);
            result.setDegraded(degraded);
            result.setModelVersion(joinModels(models));
            result.setNotes(notes);
            result.setMissingFields(buildMissingFields(result));
            result.setFieldEvidence(buildEvidence(facts, rules, root));

            // 7) 组装返回结果与aiParsedInfo（提交时回传），并写解析日志
            String description = buildDescription(text, facts, root);
            String modelReason = root == null ? "" : firstText(root, "reason");
            Map<String, Object> info = new LinkedHashMap<>();
            info.put("parseId", parseId);
            info.put("title", result.getTitle());
            info.put("summary", result.getSummary());
            info.put("description", description);
            info.put("categoryCode", result.getCategoryCode());
            info.put("categoryId", result.getCategoryId());
            info.put("categoryName", result.getCategoryName());
            info.put("building", result.getBuilding());
            info.put("room", result.getRoom());
            info.put("emergencyLevel", result.getEmergencyLevel());
            info.put("appointmentTime", result.getAppointmentTime());
            info.put("confidence", result.getConfidence());
            info.put("needConfirm", result.isNeedConfirm());
            info.put("userConfirmed", false);
            info.put("confirmed", false);
            info.put("degraded", degraded);
            info.put("mock", anyMock);
            info.put("modelVersion", result.getModelVersion());
            info.put("similarCases", similarCases);
            info.put("notes", notes);
            info.put("missingFields", result.getMissingFields());
            info.put("fieldEvidence", result.getFieldEvidence());
            info.put("imageFacts", facts);
            info.put("ruleInference", toRuleMap(rules));
            if (!modelReason.isEmpty()) {
                info.put("modelReason", modelReason);
            }
            info.put("edits", new LinkedHashMap<String, Object>());
            result.setAiParsedInfo(writeJson(info));
            logParse(parseId, rawRequest.toString(), rawResponse.toString(), result.getAiParsedInfo(),
                    result.getModelVersion(), start, anyMock, degraded);
            return result;
        } catch (Exception e) {
            // 8) 异常总兜底：返回可提交的fallback结果，并记录降级日志
            RepairParseResult fallback = fallbackResult(text, notes, e);
            logParse(parseId, rawRequest.toString(), rawResponse.toString(), fallback.getAiParsedInfo(),
                    joinModels(models), start, anyMock, true);
            return fallback;
        }
    }

    private RepairImageFacts extractFacts(String text, List<MultipartFile> images, List<String> imageTypes,
                                          List<String> notes) {
        try {
            if (imageTypes == null || imageTypes.isEmpty()) {
                return imageFactExtractor.extract(text, images);
            }
            return imageFactExtractor.extract(text, images, imageTypes);
        } catch (Exception e) {
            addNote(notes, "图片事实提取失败：" + e.getMessage());
            RepairImageFacts facts = new RepairImageFacts();
            facts.setFailed(true);
            facts.setNeedManualConfirm(true);
            return facts;
        }
    }

    private void validateImages(List<MultipartFile> images) {
        if (images == null || images.isEmpty()) {
            return;
        }
        if (images.size() > 3) {
            throw new IllegalArgumentException("最多上传 3 张图片");
        }
        for (MultipartFile file : images) {
            if (file == null || file.isEmpty()) {
                continue;
            }
            if (file.getSize() > ImageDataUriSupport.MAX_IMAGE_BYTES) {
                throw new IllegalArgumentException("单张图片不能超过 10MB");
            }
            String contentType = file.getContentType();
            boolean allowed = contentType != null && !contentType.isBlank()
                    ? ImageDataUriSupport.ALLOWED_MIME_TYPES.contains(contentType.toLowerCase(Locale.ROOT))
                    : hasAllowedExtension(file.getOriginalFilename());
            if (!allowed) {
                throw new IllegalArgumentException("仅支持 JPG、PNG、WEBP 图片");
            }
        }
    }

    private boolean hasAllowedExtension(String name) {
        if (name == null) {
            return false;
        }
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png") || lower.endsWith(".webp");
    }

    private List<Map<String, Object>> loadCategories() {
        try {
            return jdbcTemplate == null ? List.of() : jdbcTemplate.queryForList(CATEGORY_SQL);
        } catch (Exception e) {
            return List.of();
        }
    }

    private String buildFullText(String text, RepairImageFacts facts) {
        StringBuilder builder = new StringBuilder();
        appendLine(builder, clean(text));
        appendLine(builder, clean(facts.getVisibleText()));
        appendLine(builder, clean(facts.getOcrText()));
        appendLine(builder, clean(facts.getFaultEvidence()));
        appendLine(builder, clean(facts.getDeviceType()));
        return builder.toString().trim();
    }

    private String buildUserPrompt(String text, RepairImageFacts facts, RepairParseRuleEngine.RuleOutcome rules) {
        StringBuilder prompt = new StringBuilder();
        prompt.append("用户描述：").append(cut(clean(text), 800)).append('\n');
        prompt.append("图片可见事实：设备=").append(clean(facts.getDeviceType()))
                .append("；异常=").append(clean(facts.getFaultEvidence()))
                .append("；可见文字=").append(clean(facts.getVisibleText())).append('\n');
        prompt.append("本地规则已确定：楼栋=").append(clean(rules.getBuilding()))
                .append("，房间=").append(clean(rules.getRoom()))
                .append("，类别=").append(clean(rules.getCategoryCode()))
                .append("，紧急度=").append(clean(rules.getEmergencyLevel()))
                .append("，预约时间=").append(clean(rules.getAppointmentTime())).append('\n');
        prompt.append("请据此生成 title 与 summary（一句话结论），只返回JSON。");
        return prompt.toString();
    }
private Map<String, ParseFieldEvidence> buildEvidence(RepairImageFacts facts,
                                                          RepairParseRuleEngine.RuleOutcome rules,
                                                          JsonNode root) {
        Map<String, ParseFieldEvidence> evidence = new LinkedHashMap<>();
        if (rules.getEvidence() != null) {
            evidence.putAll(rules.getEvidence());
        }
        if (!clean(facts.getOcrText()).isEmpty()) {
            putEvidence(evidence, "image_ocr", facts.getOcrText(), "OCR", "OCR 识别文字",
                    facts.getOcrConfidence(), facts.getOcrConfidence() != null && facts.getOcrConfidence() < 0.6);
        }
        if (!clean(facts.getFaultEvidence()).isEmpty()) {
            putEvidence(evidence, "image_fact", facts.getFaultEvidence(), "VISION", "图片可见现象",
                    facts.getConfidence(), facts.isNeedManualConfirm());
        }
        return evidence;
    }

    private void putEvidence(Map<String, ParseFieldEvidence> evidence, String field, String value,
                             String source, String detail, Double confidence, boolean needConfirm) {
        String text = clean(value);
        if (text.isEmpty()) {
            return;
        }
        evidence.put(field, new ParseFieldEvidence(factText(text), source, detail,
                confidence == null ? null : round(confidence), needConfirm));
    }

    private String factText(String value) {
        return cut(clean(value).replace('\n', ' '), 160);
    }

    private List<String> buildMissingFields(RepairParseResult result) {
        List<String> missing = new ArrayList<>();
        if (clean(result.getTitle()).isEmpty()) {
            missing.add("title");
        }
        if (clean(result.getBuilding()).isEmpty()) {
            missing.add("building");
        }
        if (clean(result.getRoom()).isEmpty()) {
            missing.add("room");
        }
        if (clean(result.getCategoryName()).isEmpty() || "其他报修".equals(result.getCategoryName())) {
            missing.add("category");
        }
        return missing;
    }

    private double ruleConfidence(RepairParseRuleEngine.RuleOutcome rules) {
        List<Double> values = new ArrayList<>();
        if (rules.getEvidence() != null) {
            for (String key : List.of("building", "room", "category", "emergency")) {
                ParseFieldEvidence item = rules.getEvidence().get(key);
                if (item != null && item.getConfidence() != null && item.getConfidence() > 0) {
                    values.add(item.getConfidence());
                }
            }
        }
        if (values.isEmpty()) {
            return 0.7;
        }
        double total = 0;
        for (Double value : values) {
            total += value;
        }
        return total / values.size();
    }

    private double calculateConfidence(Double ruleConfidence, Double modelConfidence,
                                       RepairImageFacts facts, boolean degraded) {
        double value = ruleConfidence == null ? 0.5 : clamp(ruleConfidence);
        if (modelConfidence != null) {
            value = value * 0.55 + clamp(modelConfidence) * 0.45;
        }
        if (!clean(facts.getOcrText()).isEmpty() || !clean(facts.getFaultEvidence()).isEmpty()) {
            double imageConfidence = facts.getConfidence() == null ? 0.5 : clamp(facts.getConfidence());
            value = value * 0.75 + imageConfidence * 0.25;
        }
        if (degraded) {
            value -= 0.18;
        }
        return clamp(value);
    }

    private RepairParseResult fallbackResult(String text, List<String> notes, Exception e) {
        RepairParseResult result = new RepairParseResult();
        result.setParseId(UUID.randomUUID().toString());
        result.setTitle(cut(clean(text).replace('\n', ' '), 50));
        if (result.getTitle().isEmpty()) {
            result.setTitle("报修内容待补充");
        }
        result.setCategoryName("其他报修");
        result.setCategoryCode("OTHER");
        result.setEmergencyLevel("NORMAL");
        result.setConfidence(0.2);
        result.setNeedConfirm(true);
        result.setDegraded(true);
        addNote(notes, "解析异常，已保留原文：" + e.getMessage());
        result.setNotes(notes);
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("parseId", result.getParseId());
        info.put("title", result.getTitle());
        info.put("description", clean(text));
        info.put("needConfirm", true);
        info.put("userConfirmed", false);
        info.put("confirmed", false);
        info.put("degraded", true);
        info.put("notes", notes);
        info.put("edits", new LinkedHashMap<String, Object>());
        result.setAiParsedInfo(writeJson(info));
        return result;
    }

    private Map<String, Object> toRuleMap(RepairParseRuleEngine.RuleOutcome rules) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("building", clean(rules.getBuilding()));
        map.put("room", clean(rules.getRoom()));
        map.put("categoryCode", clean(rules.getCategoryCode()));
        map.put("emergencyLevel", clean(rules.getEmergencyLevel()));
        map.put("appointmentTime", clean(rules.getAppointmentTime()));
        map.put("title", clean(rules.getTitle()));
        map.put("evidence", rules.getEvidence());
        map.put("notes", rules.getNotes());
        return map;
    }

    private Long findCategoryId(String candidate, List<Map<String, Object>> categories) {
        Map<String, Object> row = ruleEngine.matchCategory(candidate, categories);
        return row == null ? null : toLong(row.get("id"));
    }

    private Map<String, Object> categoryRow(String code, String name, Long id) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("code", code);
        row.put("name", name);
        row.put("id", id);
        return row;
    }

    private String defaultCategoryName(String code) {
        if (code == null) {
            return "其他报修";
        }
        return switch (code) {
            case "WATER" -> "水类故障";
            case "NETWORK" -> "网络通讯";
            case "FURNITURE" -> "门窗家具";
            case "APPLIANCE" -> "设备与电器";
            case "ELECTRIC" -> "电类故障";
            case "CIVIL" -> "土建设施";
            default -> "其他报修";
        };
    }

    private Long defaultCategoryId(String code) {
        if (code == null) {
            return 5L;
        }
        return switch (code) {
            case "WATER" -> 1L;
            case "NETWORK" -> 2L;
            case "FURNITURE" -> 3L;
            case "APPLIANCE" -> 4L;
            case "OTHER" -> 5L;
            case "ELECTRIC" -> 6L;
            case "CIVIL" -> 7L;
            default -> 5L;
        };
    }

    private String deriveTitle(String text, RepairImageFacts facts, String categoryName) {
        String source = clean(text).isEmpty() ? clean(facts.getFaultEvidence()) : clean(text);
        if (source.isEmpty()) {
            return "报修内容待补充";
        }
        String compact = source.replace('\n', ' ').replaceAll("\\s+", " ");
        if (compact.contains("空调") && (compact.contains("制冷") || compact.contains("不凉"))) {
            return "空调不制冷";
        }
        if (compact.contains("漏水") || compact.contains("渗水")) {
            return "漏水报修";
        }
        if (compact.contains("断网") || compact.contains("网络") || compact.contains("WiFi")) {
            return "网络故障报修";
        }
        int end = compact.length();
        for (char ch : new char[]{',', '，', '。', '；', ';'}) {
            int index = compact.indexOf(ch);
            if (index > 4 && index < end) {
                end = index;
            }
        }
        String title = compact.substring(0, end).trim();
        if (title.isEmpty() || title.length() < 3) {
            title = clean(categoryName).isEmpty() ? "设备故障报修" : clean(categoryName) + "报修";
        }
        return cut(title, 50);
    }

    private String buildSummary(String title, String categoryName, String emergency, String building, String room) {
        StringBuilder sb = new StringBuilder();
        if (!clean(building).isEmpty()) {
            sb.append(clean(building));
            if (!clean(room).isEmpty()) {
                sb.append(clean(room));
            }
            sb.append(' ');
        }
        if (!clean(categoryName).isEmpty()) {
            sb.append('【').append(clean(categoryName)).append('】');
        }
        sb.append(clean(title));
        if ("HIGH".equals(emergency)) {
            sb.append("（紧急）");
        } else if ("MEDIUM".equals(emergency)) {
            sb.append("（较急）");
        }
        return cut(sb.toString(), 60);
    }

    private String buildDescription(String text, RepairImageFacts facts, JsonNode root) {
        StringBuilder builder = new StringBuilder();
        appendLine(builder, clean(text));
        if (!clean(facts.getOcrText()).isEmpty()) {
            appendLine(builder, "图片文字：" + factText(facts.getOcrText()));
        }
        if (!clean(facts.getVisibleText()).isEmpty() && !facts.getVisibleText().equals(facts.getOcrText())) {
            appendLine(builder, "图片可见信息：" + factText(facts.getVisibleText()));
        }
        if (!clean(facts.getFaultEvidence()).isEmpty()) {
            appendLine(builder, "图片现象：" + factText(facts.getFaultEvidence()));
        }
        if (root != null) {
            String modelDescription = firstText(root, "description", "detail");
            if (!modelDescription.isEmpty() && builder.indexOf(modelDescription) < 0) {
                appendLine(builder, factText(modelDescription));
            }
        }
        String result = builder.toString().trim();
        return result.isEmpty() ? "用户未填写详细描述" : cut(result, 800);
    }

    private String extractJsonObject(String raw) {
        String text = raw == null ? "" : raw.trim();
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start >= 0 && end > start) {
            return text.substring(start, end + 1);
        }
        return "{}";
    }

    private String firstText(JsonNode root, String... keys) {
        if (root == null) {
            return "";
        }
        for (String key : keys) {
            JsonNode node = root.get(key);
            if (node != null && !node.isNull()) {
                String text = node.asText("").trim();
                if (!text.isBlank() && !"null".equalsIgnoreCase(text)) {
                    return text;
                }
            }
        }
        return "";
    }

    private Double readConfidence(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        double value;
        try {
            value = node.isNumber() ? node.asDouble() : Double.parseDouble(node.asText("0").replace("%", "").trim());
        } catch (NumberFormatException e) {
            return null;
        }
        if (value > 1 && value <= 100) {
            value /= 100.0;
        }
        return clamp(value);
    }

    private String normalizeEmergency(String value) {
        String text = clean(value).toUpperCase(Locale.ROOT);
        if (text.contains("HIGH") || text.contains("紧急") || text.contains("高")) {
            return "HIGH";
        }
        if (text.contains("MEDIUM") || text.contains("中")) {
            return "MEDIUM";
        }
        if (text.contains("LOW") || text.contains("低")) {
            return "LOW";
        }
        if (text.equals("NORMAL")) {
            return "NORMAL";
        }
        return "";
    }

    private String normalizeRoom(String value) {
        return clean(value).replaceAll("室$", "").replaceAll("房$", "").trim();
    }

    private void logParse(String parseId, String rawRequest, String rawResponse, String parsedResult,
                          String modelVersion, long start, boolean mock, boolean degraded) {
        if (parseLogService == null) {
            return;
        }
        parseLogService.create(parseId, AuthContext.userId(), rawRequest, rawResponse, parsedResult,
                modelVersion, System.currentTimeMillis() - start, mock, degraded);
    }

    private void addModel(List<String> models, String model) {
        String text = clean(model);
        if (!text.isEmpty() && !models.contains(text)) {
            models.add(text);
        }
    }

    private String joinModels(List<String> models) {
        if (models == null || models.isEmpty()) {
            return "";
        }
        return cut(String.join(" | ", models), 255);
    }

    private void append(StringBuilder builder, String label, String value) {
        String text = clean(value);
        if (!text.isEmpty()) {
            builder.append(label).append(cut(text, 6000)).append('\n');
        }
    }

    private void appendLine(StringBuilder builder, String value) {
        String text = clean(value);
        if (!text.isEmpty()) {
            if (builder.length() > 0) {
                builder.append('\n');
            }
            builder.append(text);
        }
    }

    private void addNote(List<String> notes, String note) {
        String text = clean(note);
        if (!text.isEmpty() && notes.size() < 12 && !notes.contains(text)) {
            notes.add(text);
        }
    }

    private double clamp(double value) {
        if (value < 0) {
            return 0.0;
        }
        return Math.min(value, 1.0);
    }

    private double round(double value) {
        return Math.round(clamp(value) * 100.0) / 100.0;
    }

    private String clean(String value) {
        return value == null ? "" : value.trim();
    }

    private String cut(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }

    private String value(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private Long toLong(Object value) {
        if (value instanceof Number) {
            return ((Number) value).longValue();
        }
        try {
            return value == null || String.valueOf(value).isBlank() ? null : Long.valueOf(String.valueOf(value));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            return "{}";
        }
    }
}
