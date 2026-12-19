package com.example.campusrepair.service.diagnosis;

import com.example.campusrepair.dto.DiagnosisResult;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 生成/证据层相关性门控。
 *
 * <p>只过滤进入 LLM prompt、安全提醒与 citations 的明显无关候选：
 * 1. 与当前问题明显跨设备/跨领域（例如问门异响却带出空调文档分块或改约工单条目）；
 * 2. 同一领域但故障现象明显冲突（例如问门异响却引用“门锁打不开”）。
 *
 * <p>不修改 {@code KnowledgeRetrievalService} / Reranker 的召回、排序与 Top-K 逻辑，
 * 以避免破坏已验收的“低相似度正确分块由 Reranker 救回”等检索质量行为。
 */
public final class EvidenceRelevanceFilter {

    private static final String DOMAIN_SERVICE = "服务";
    private static final String DOMAIN_DOOR = "门锁";

    /** 识别“门”相关语义，同时排除“上门/专门/部门/热门”等非门体含义。 */
    private static final Pattern DOOR_PATTERN = Pattern.compile(
            "(?<![上专部热冷入出])门(?![面票市类道儿])"
                    + "|合页|铰链|锁舌|锁芯|门锁|门把|门吸|门框|门扇|门体|门板|门轴");

    private static final Map<String, List<String>> DEVICE_KEYWORDS = createDeviceKeywords();

    private static final List<String> SERVICE_KEYWORDS = List.of(
            "改约", "工单", "上门", "预约", "催单", "接单", "师傅来", "师傅还没",
            "多久", "报修流程", "提交报修", "报修信息", "报修申请", "报修咨询",
            "怎么报修", "如何报修", "报修单");

    private static final List<String> NOISE_WORDS = List.of(
            "异响", "响声", "声音", "噪音", "杂音", "嘎吱", "嘎嘎", "吱呀", "咯吱", "吱嘎",
            "嗡嗡", "轰鸣", "敲击", "摩擦声", "震动", "抖动", "响");

    private static final List<String> NOISE_FALSE_POSITIVES = List.of(
            "影响", "响应", "音响", "响亮", "不响", "没有声音", "没声音", "无声音", "没有异响", "没异响", "无异响");

    private static final Map<String, List<String>> SYMPTOM_KEYWORDS = createSymptomKeywords();

    private EvidenceRelevanceFilter() {
    }

    /**
     * 过滤明显无关的候选。保持传入顺序，不凭空新增证据。
     */
    public static List<DiagnosisResult.Match> filter(String query, List<DiagnosisResult.Match> matches) {
        if (matches == null || matches.isEmpty()) {
            return List.of();
        }
        String queryText = query == null ? "" : query;
        String queryDomain = detectDomain(queryText);
        boolean queryServiceIntent = containsServiceKeyword(queryText);
        Set<String> querySymptoms = extractSymptoms(queryText);
        List<DiagnosisResult.Match> relevant = new ArrayList<>();
        for (DiagnosisResult.Match match : matches) {
            if (match == null) {
                continue;
            }
            String primaryText = matchPrimaryText(match);
            String matchDomain = detectDomain(primaryText);
            if (matchDomain == null && isDocumentMatch(match)) {
                matchDomain = detectDomain(primaryText + " " + abbreviate(match.getAnswer(), 180));
            }
            if (isCrossDomainMismatch(queryDomain, matchDomain, queryServiceIntent)) {
                continue;
            }
            Set<String> matchSymptoms = extractSymptoms(matchSymptomText(match));
            if (!querySymptoms.isEmpty() && !matchSymptoms.isEmpty()
                    && Collections.disjoint(querySymptoms, matchSymptoms)) {
                continue;
            }
            relevant.add(match);
        }
        return relevant;
    }

    private static boolean isCrossDomainMismatch(String queryDomain, String matchDomain,
                                                  boolean queryServiceIntent) {
        if (queryDomain == null || matchDomain == null || queryDomain.equals(matchDomain)) {
            return false;
        }
        // 用户明确问改约/上门/工单等服务问题（即使句子里带了设备名），服务类依据仍可保留。
        return !(queryServiceIntent && DOMAIN_SERVICE.equals(matchDomain));
    }

    private static String matchPrimaryText(DiagnosisResult.Match match) {
        if (match == null) {
            return "";
        }
        if (isDocumentMatch(match)) {
            return safe(match.getDocumentName()) + " " + safe(match.getTitle())
                    + " " + safe(match.getSectionTitle());
        }
        return safe(match.getTitle()) + " " + safe(match.getQuestion());
    }

    private static String matchSymptomText(DiagnosisResult.Match match) {
        if (match == null) {
            return "";
        }
        if (isDocumentMatch(match)) {
            return matchPrimaryText(match) + " " + safe(match.getAnswer());
        }
        return safe(match.getTitle()) + " " + safe(match.getQuestion()) + " " + safe(match.getAnswer());
    }

    private static boolean isDocumentMatch(DiagnosisResult.Match match) {
        return "DOCUMENT_CHUNK".equals(match.getSourceType());
    }

    private static String detectDomain(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        String bestDevice = null;
        int bestHits = 0;
        int bestFirstPos = Integer.MAX_VALUE;
        for (Map.Entry<String, List<String>> entry : DEVICE_KEYWORDS.entrySet()) {
            int[] hitsAndPos = DOMAIN_DOOR.equals(entry.getKey())
                    ? doorHits(lower)
                    : keywordHits(lower, entry.getValue());
            int hits = hitsAndPos[0];
            int firstPos = hitsAndPos[1];
            if (hits <= 0) {
                continue;
            }
            if (hits > bestHits || (hits == bestHits && firstPos < bestFirstPos)) {
                bestHits = hits;
                bestFirstPos = firstPos;
                bestDevice = entry.getKey();
            }
        }
        if (bestDevice != null) {
            return bestDevice;
        }
        return containsServiceKeyword(lower) ? DOMAIN_SERVICE : null;
    }

    private static int[] doorHits(String text) {
        Matcher matcher = DOOR_PATTERN.matcher(text);
        int hits = 0;
        int firstPos = Integer.MAX_VALUE;
        while (matcher.find()) {
            hits++;
            if (firstPos == Integer.MAX_VALUE) {
                firstPos = matcher.start();
            }
        }
        return new int[]{hits, firstPos};
    }

    private static int[] keywordHits(String text, List<String> keywords) {
        int hits = 0;
        int firstPos = Integer.MAX_VALUE;
        for (String keyword : keywords) {
            int pos = text.indexOf(keyword.toLowerCase(Locale.ROOT));
            if (pos >= 0) {
                hits++;
                if (pos < firstPos) {
                    firstPos = pos;
                }
            }
        }
        return new int[]{hits, firstPos};
    }

    private static boolean containsServiceKeyword(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        for (String keyword : SERVICE_KEYWORDS) {
            if (lower.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    private static Set<String> extractSymptoms(String text) {
        Set<String> symptoms = new LinkedHashSet<>();
        if (text == null || text.isBlank()) {
            return symptoms;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        for (Map.Entry<String, List<String>> entry : SYMPTOM_KEYWORDS.entrySet()) {
            if ("异响".equals(entry.getKey())) {
                if (containsNoise(lower)) {
                    symptoms.add(entry.getKey());
                }
                continue;
            }
            for (String keyword : entry.getValue()) {
                if (lower.contains(keyword)) {
                    symptoms.add(entry.getKey());
                    break;
                }
            }
        }
        return symptoms;
    }

    private static boolean containsNoise(String lowerText) {
        String cleaned = lowerText;
        for (String falsePositive : NOISE_FALSE_POSITIVES) {
            cleaned = cleaned.replace(falsePositive, "");
        }
        for (String word : NOISE_WORDS) {
            if (cleaned.contains(word)) {
                return true;
            }
        }
        return false;
    }

    private static Map<String, List<String>> createDeviceKeywords() {
        Map<String, List<String>> map = new LinkedHashMap<>();
        // 家电放前面：像“洗衣机门打不开”同时含“门”，优先归家电。
        map.put("家电", List.of("洗衣机", "冰箱", "微波炉", "电风扇", "吹风机", "电视"));
        map.put(DOMAIN_DOOR, List.of());
        map.put("水暖", List.of(
                "水龙头", "花洒", "淋浴", "水管", "水锤", "阀门", "马桶", "下水道", "饮水机",
                "排水管", "漏水", "积水", "渗水", "地漏", "水槽", "洗脸池", "水箱"));
        map.put("供电", List.of(
                "停电", "断电", "插座", "插排", "跳闸", "电闸", "空开", "漏电", "电表",
                "供电", "没电", "无电", "空气开关"));
        map.put("空调", List.of(
                "空调", "外机", "室内机", "制冷", "制热", "冷气", "遥控器", "出风口", "冷凝水", "滤网"));
        map.put("热水器", List.of("热水器", "洗澡水"));
        map.put("网络", List.of("路由器", "wifi", "断网", "网络", "宽带", "网线"));
        map.put("家具", List.of("衣柜", "柜门", "抽屉", "床架", "书桌", "椅子", "床板", "书架"));
        map.put("灯具", List.of("台灯", "灯管", "灯具", "照明", "灯泡", "电灯"));
        return Collections.unmodifiableMap(map);
    }

    private static Map<String, List<String>> createSymptomKeywords() {
        Map<String, List<String>> map = new LinkedHashMap<>();
        map.put("异响", List.of());
        map.put("漏水", List.of(
                "漏水", "滴水", "积水", "渗水", "漏液", "排水不畅", "返水", "水渍",
                "潮湿", "冷凝水", "漫水"));
        map.put("无法启动", List.of(
                "无法启动", "不启动", "开不了机", "不开机", "无法开机", "没反应", "无反应",
                "没有反应", "没响应", "没有响应", "无响应", "启动不了", "起不来", "不工作",
                "按了没反应", "不通电", "无法运行", "不能开机"));
        map.put("制冷制热", List.of(
                "不制冷", "不制热", "不够凉", "不够热", "不凉快", "不凉爽", "制冷效果差",
                "制冷", "制热", "制冷模式", "制热模式", "降温"));
        map.put("水温", List.of(
                "水温", "忽冷忽热", "忽上忽下", "忽高忽低", "一会烫", "一会凉", "一会儿烫",
                "一会儿凉", "洗澡水", "水不热", "热水不热", "水忽冷"));
        map.put("打不开卡住", List.of(
                "打不开", "无法打开", "拧不动", "转不动", "打不开门", "关不上", "锁不上",
                "锁不住", "卡住", "卡死", "卡顿", "卡阻", "拔不出", "抽不出", "拧不开",
                "松动", "下垂", "下坠", "歪斜", "错位", "对不齐", "合不上", "推不动",
                "拉不动", "卡着"));
        map.put("异味高温", List.of(
                "异味", "焦糊", "焦味", "糊味", "冒烟", "烟", "火花", "发热", "发烫",
                "烫手", "烧焦", "烧糊", "反味", "酸味", "臭味"));
        map.put("供电异常", List.of(
                "跳闸", "停电", "断电", "漏电", "没电", "无电", "电闸", "空开",
                "空气开关", "合不上闸", "跳闸合不上", "短路"));
        map.put("出水异常", List.of(
                "不出水", "没水", "不出热水", "水小", "水压小", "停水", "出水小"));
        map.put("网络异常", List.of(
                "断网", "没网", "连不上", "掉线", "网速慢", "很卡"));
        return Collections.unmodifiableMap(map);
    }

    private static String safe(String text) {
        return text == null ? "" : text;
    }

    private static String abbreviate(String text, int max) {
        String clean = safe(text).trim();
        return clean.length() <= max ? clean : clean.substring(0, max);
    }
}
