package com.example.campusrepair.service;

import com.example.campusrepair.dto.ParseFieldEvidence;
import com.example.campusrepair.dto.RepairImageFacts;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class RepairParseRuleEngine {

    // 规则抽取：楼栋/房间/时间等硬字段优先用正则，避免模型幻觉
    private static final Pattern BUILDING_PATTERN = Pattern.compile(
            "([\\u4e00-\\u9fa5A-Za-z]{0,8}(?:[0-9一二三四五六七八九十]{1,3}|[A-Za-z])\\s*(?:号)?(?:宿舍楼|公寓楼|公寓|号楼|栋|楼|座))");

    private static final Pattern ROOM_PATTERN = Pattern.compile(
            "(?<![0-9A-Za-z])([A-Za-z]?\\d{3,5}(?:室|房)?)(?![0-9])");

    private static final Pattern ISO_DATE_TIME = Pattern.compile(
            "(\\d{4})[-/](\\d{1,2})[-/](\\d{1,2})[ T](\\d{1,2}):(\\d{2})");

    private static final Pattern NATURAL_DATE_TIME = Pattern.compile(
            "(今天|明天|后天)?\\s*(上午|中午|下午|晚上)?\\s*([0-9零一二三四五六七八九十]{1,3})\\s*(?::([0-9]{1,2})|(点半|点|时))?");

    private static final DateTimeFormatter APPOINTMENT_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");

    // 分类词典/别名/紧急度关键词：规则层可解释、可调参
    private static final Map<String, List<String>> CATEGORY_WORDS = createCategoryWords();

    private static final Map<String, String> CATEGORY_ALIASES = Map.of(
            "水电维修", "WATER",
            "网络故障", "NETWORK",
            "门窗家具", "FURNITURE",
            "宿舍电器", "APPLIANCE",
            "设备与电器", "APPLIANCE",
            "报修咨询", "OTHER",
            "土建", "CIVIL",
            "土建设施", "CIVIL",
            "电类", "ELECTRIC",
            "电力", "ELECTRIC");

    private static final List<String> HIGH_WORDS = List.of(
            "爆管", "漏电", "起火", "着火", "冒烟", "火", "火花", "煤气", "燃气灶", "水浸", "水淹",
            "水漫", "跳闸合不上", "合不上闸", "跳闸", "门打不开", "门锁打不开", "锁打不开",
            "电火花", "烧焦", "焦味", "焦糊味", "糊味", "触电", "电击",
            "漏水", "停电", "断电", "没电", "断网", "不出水", "不出热水", "必须", "马上", "立即", "漏气", "煤气灶", "明火");

    private static final List<String> MEDIUM_WORDS = List.of(
            "不制冷", "不加热", "水温", "堵塞", "异味", "反味", "发臭", "打不开", "关不上", "点不着",
            "不转", "不好用", "失灵", "松了", "掉了", "裂了", "卡住", "坏了", "故障");

    private static final List<String> NEGATIONS = List.of("没有", "没", "未", "无", "不是", "不");

    private static Map<String, List<String>> createCategoryWords() {
        Map<String, List<String>> words = new LinkedHashMap<>();
        words.put("WATER", List.of("漏水", "水龙头", "水管", "下水", "马桶", "水箱", "花洒", "停水", "水压", "阀门", "水表", "排水", "淋浴", "爆管"));
        words.put("NETWORK", List.of("网络", "wifi", "路由", "断网", "无信号", "连不上", "校园网", "网口", "网线", "掉线", "上网"));
        words.put("FURNITURE", List.of("门锁", "门", "窗户", "窗", "钥匙", "桌", "椅", "床", "柜", "抽屉", "玻璃"));
        words.put("APPLIANCE", List.of("空调", "热水器", "洗衣机", "冰箱", "电风扇", "直饮水机", "烘干机", "电器", "淋浴设备"));
        words.put("OTHER", List.of("咨询", "其他", "报修咨询"));
        words.put("ELECTRIC", List.of("插座", "插排", "电闸", "空开", "空气开关", "灯具", "灯泡", "日光灯", "节能灯", "跳闸", "停电", "断电", "没电", "线路", "电表", "楼道灯", "路灯"));
        words.put("CIVIL", List.of("地砖", "地面", "墙面", "墙皮", "瓷砖", "天花", "吊顶", "洗手盆", "台盆", "坐便器", "蹲便器", "破损", "脱落"));
        return words;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class RuleOutcome {
        private String building;
        private String room;
        private String categoryCode;
        private String emergencyLevel;
        private String appointmentTime;
        private String title;
        private Map<String, ParseFieldEvidence> evidence = new LinkedHashMap<>();
        private List<String> notes = new ArrayList<>();
    }

    public RuleOutcome analyze(String text, RepairImageFacts facts) {
        // 合并“用户文字 + 图片OCR/事实”后统一做规则抽取
        String combined = combine(text, facts);
        RuleOutcome outcome = new RuleOutcome();

        String building = extractBuilding(combined);
        String room = extractRoom(combined);
        String categoryCode = inferCategoryCode(combined);
        String emergency = inferEmergency(combined);
        if (!hasText(text) && !hasFaultSignal(facts)) {
            emergency = "LOW";
        }
        String appointment = parseAppointmentTime(combined);
        String title = buildTitle(text, facts, categoryCode);

        outcome.setBuilding(building);
        outcome.setRoom(room);
        outcome.setCategoryCode(categoryCode);
        outcome.setEmergencyLevel(emergency);
        outcome.setAppointmentTime(appointment);
        outcome.setTitle(title);

        // 为每个字段记录证据来源和置信度，便于前端提示和日志追溯
        addEvidence(outcome, "title", title, "RULE", "根据描述生成标题", 0.72, false);
        addEvidence(outcome, "building", building, "RULE", building == null ? "未识别楼栋" : "楼栋正则命中", building == null ? 0 : 0.93, building == null);
        addEvidence(outcome, "room", room, "RULE", room == null ? "未识别房间号" : "房间号正则命中", room == null ? 0 : 0.93, room == null);
        addEvidence(outcome, "category", categoryCode, "RULE", categoryCode == null ? "分类词典未命中" : "分类词典命中 " + categoryCode, categoryCode == null ? 0 : 0.88, categoryCode == null);
        addEvidence(outcome, "emergency", emergency, "RULE", "关键词规则推导", "HIGH".equals(emergency) ? 0.92 : 0.68, false);
        addEvidence(outcome, "appointmentTime", appointment, "RULE", appointment == null ? "未识别时间" : "时间规则命中", appointment == null ? 0 : 0.86, false);

        if (facts != null && facts.isNeedManualConfirm()) {
            outcome.getNotes().add("图片识别结果标记为需人工确认");
        }
        if (facts != null && !facts.isRepairRelated()) {
            outcome.getNotes().add("图片与报修相关性低，请核对文字描述");
        }
        return outcome;
    }

    public String extractBuilding(String text) {
        Matcher matcher = BUILDING_PATTERN.matcher(text == null ? "" : text);
        return matcher.find() ? matcher.group(1).replaceAll("\\s+", "") : null;
    }

    public String extractRoom(String text) {
        Matcher matcher = ROOM_PATTERN.matcher(text == null ? "" : text);
        if (!matcher.find()) {
            return null;
        }
        return matcher.group(1).replaceAll("(室|房)$", "");
    }

    public String inferCategoryCode(String text) {
        String normalized = normalize(text);
        Map<String, Integer> scores = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> entry : CATEGORY_WORDS.entrySet()) {
            for (String word : entry.getValue()) {
                if (normalized.contains(word.toLowerCase(Locale.ROOT))) {
                    scores.merge(entry.getKey(), word.length(), Integer::sum);
                }
            }
        }
        String best = null;
        int bestScore = 0;
        for (Map.Entry<String, Integer> entry : scores.entrySet()) {
            if (entry.getValue() > bestScore) {
                best = entry.getKey();
                bestScore = entry.getValue();
            }
        }
        return best;
    }

    public String inferEmergency(String text) {
        String normalized = normalize(text);
        if (containsUnnegated(normalized, HIGH_WORDS)) {
            return "HIGH";
        }
        if (containsAny(normalized, MEDIUM_WORDS)) {
            return "MEDIUM";
        }
        if (normalized.contains("咨询")) {
            return "LOW";
        }
        return "MEDIUM";
    }

    public String parseAppointmentTime(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String normalized = raw.trim().replaceAll("\\s+", " ");
        Matcher iso = ISO_DATE_TIME.matcher(normalized);
        if (iso.find()) {
            return format(parseInt(iso.group(1)), parseInt(iso.group(2)), parseInt(iso.group(3)),
                    parseInt(iso.group(4)), parseInt(iso.group(5)));
        }
        Matcher matcher = NATURAL_DATE_TIME.matcher(normalized);
        while (matcher.find()) {
            String dayWord = matcher.group(1);
            String period = matcher.group(2);
            String rawHour = matcher.group(3);
            String colonMinute = matcher.group(4);
            String half = matcher.group(5);
            if (dayWord == null && period == null && colonMinute == null && half == null) {
                continue;
            }
            int hour = parseChineseNumber(rawHour);
            int minute = colonMinute == null ? 0 : parseInt(colonMinute);
            if ("点半".equals(half)) {
                minute = 30;
            }
            hour = applyPeriod(hour, period);
            if (hour < 0 || hour > 23 || minute < 0 || minute > 59) {
                continue;
            }
            LocalDate date = LocalDate.now();
            if ("明天".equals(dayWord)) {
                date = date.plusDays(1);
            } else if ("后天".equals(dayWord)) {
                date = date.plusDays(2);
            }
            LocalDateTime when = date.atTime(hour, minute);
            if (when.isBefore(LocalDateTime.now().plusMinutes(30))) {
                when = when.plusDays(1);
            }
            return when.format(APPOINTMENT_FORMAT);
        }
        return null;
    }

    public Map<String, Object> matchCategory(String candidate, List<Map<String, Object>> categories) {
        if (candidate == null || candidate.isBlank() || categories == null) {
            return null;
        }
        String target = normalize(candidate);
        String alias = CATEGORY_ALIASES.get(target);
        if (alias != null) {
            return findByCode(categories, alias);
        }
        Map<String, Object> best = null;
        int bestScore = 0;
        for (Map<String, Object> category : categories) {
            String name = normalize(String.valueOf(category.get("name")));
            String code = normalize(String.valueOf(category.get("code")));
            if (code.equals(target) || name.equals(target)) {
                return category;
            }
            int score = overlap(name, target) + overlap(code, target);
            String categoryCode = String.valueOf(category.get("code"));
            List<String> words = CATEGORY_WORDS.get(categoryCode);
            if (words != null) {
                for (String word : words) {
                    if (target.contains(word.toLowerCase(Locale.ROOT))) {
                        score += word.length();
                    }
                }
            }
            if (score > bestScore) {
                best = category;
                bestScore = score;
            }
        }
        if (best != null) {
            return best;
        }
        String inferred = inferCategoryCode(target);
        return inferred == null ? null : findByCode(categories, inferred);
    }

    public Map<String, Object> findByCode(List<Map<String, Object>> categories, String code) {
        if (categories == null || code == null) {
            return null;
        }
        for (Map<String, Object> category : categories) {
            if (code.equalsIgnoreCase(String.valueOf(category.get("code")))) {
                return category;
            }
        }
        return null;
    }

    private String combine(String text, RepairImageFacts facts) {
        StringBuilder sb = new StringBuilder();
        append(sb, text);
        if (facts != null) {
            append(sb, facts.getVisibleText());
            append(sb, facts.getFaultEvidence());
            append(sb, facts.getDeviceType());
        }
        return sb.toString();
    }

    private boolean hasFaultSignal(RepairImageFacts facts) {
        return facts != null && hasText(facts.getFaultEvidence());
    }

    private void append(StringBuilder sb, String value) {
        if (value != null && !value.isBlank()) {
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(value.trim());
        }
    }

    private String buildTitle(String text, RepairImageFacts facts, String categoryCode) {
        String source = facts != null && hasText(facts.getFaultEvidence())
                ? facts.getFaultEvidence()
                : (hasText(text) ? text : categoryCode);
        if (!hasText(source)) {
            source = "报修";
        }
        String title = source.trim().replaceAll("\\s+", " ");
        return title.length() > 50 ? title.substring(0, 50) : title;
    }

    private boolean containsAny(String text, List<String> words) {
        String lower = normalize(text);
        for (String word : words) {
            if (lower.contains(word.toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    private boolean containsUnnegated(String text, List<String> words) {
        String lower = normalize(text);
        for (String word : words) {
            String needle = word.toLowerCase(Locale.ROOT);
            int index = lower.indexOf(needle);
            while (index >= 0) {
                String prefix = lower.substring(Math.max(0, index - 8), index);
                if (!containsAny(prefix, NEGATIONS)) {
                    return true;
                }
                index = lower.indexOf(needle, index + needle.length());
            }
        }
        return false;
    }

    private int overlap(String a, String b) {
        if (!hasText(a) || !hasText(b)) {
            return 0;
        }
        if (a.equals(b)) {
            return 100;
        }
        if (a.contains(b) || b.contains(a)) {
            return Math.min(a.length(), b.length()) * 2;
        }
        return 0;
    }

    private void addEvidence(RuleOutcome outcome, String field, String value, String source,
                             String evidence, double confidence, boolean needConfirm) {
        outcome.getEvidence().put(field, new ParseFieldEvidence(value, source, evidence, confidence, needConfirm));
    }

    private String format(int year, int month, int day, int hour, int minute) {
        return LocalDateTime.of(year, month, day, hour, minute).format(APPOINTMENT_FORMAT);
    }

    private int applyPeriod(int hour, String period) {
        if ("下午".equals(period) || "晚上".equals(period)) {
            return hour < 12 ? hour + 12 : hour;
        }
        if ("中午".equals(period)) {
            return hour == 12 ? 12 : hour + 12;
        }
        if ("上午".equals(period) && hour == 12) {
            return 0;
        }
        return hour;
    }

    private int parseChineseNumber(String raw) {
        String value = raw == null ? "" : raw.trim();
        if (value.matches("\\d{1,2}")) {
            return parseInt(value);
        }
        if ("十".equals(value)) {
            return 10;
        }
        if (value.startsWith("十")) {
            return 10 + digit(value.substring(1));
        }
        if (value.endsWith("十")) {
            return digit(value.substring(0, value.length() - 1)) * 10;
        }
        if (value.length() == 2) {
            return digit(value.substring(0, 1)) * 10 + digit(value.substring(1));
        }
        return digit(value);
    }

    private int digit(String raw) {
        return switch (raw) {
            case "零", "〇" -> 0;
            case "一" -> 1;
            case "二", "两" -> 2;
            case "三" -> 3;
            case "四" -> 4;
            case "五" -> 5;
            case "六" -> 6;
            case "七" -> 7;
            case "八" -> 8;
            case "九" -> 9;
            default -> 0;
        };
    }

    private int parseInt(String raw) {
        try {
            return Integer.parseInt(raw);
        } catch (Exception ignored) {
            return 0;
        }
    }

    private String normalize(String text) {
        return text == null ? "" : text.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
    }

    private boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
