package com.example.campusrepair.service.rag;

import com.example.campusrepair.config.RagProperties;
import com.example.campusrepair.dto.DiagnosisResult;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 本地启发式重排序。
 *
 * <p><b>注意</b>：这不是 Cross-Encoder 神经网络重排序，而是基于词面与领域概念词典的启发式排序。
 * 查询先做错别字/口语规范化，再按领域词典最长匹配抽取概念（概念内同义词组折叠），
 * 候选集内按标题/正文字符串包含计算概念覆盖、稀有概念覆盖，并结合 BM25 归一化分与 RRF 先验。
 *
 * <p>非正文分块、通用 FAQ 章节、故障主题冲突、模板化问题、过长正文会降权；
 * 查询出现危险信号时安全章节会加权。它只调整 Top-K 截断前的顺序，不改变检索通道与可见性规则。
 */
@Component
@Primary
@RequiredArgsConstructor
public class HeuristicReranker implements Reranker {

    private static final double W_HEADING = 0.30;
    private static final double W_BODY = 0.25;
    private static final double W_RARE = 0.15;
    private static final double W_LEXICAL = 0.10;
    private static final double W_PRIOR = 0.05;

    /** 目录 / 关键词索引 / 封面这类“非正文”分块，命中后也不应该成为答案主证据 */
    private static final List<String> NON_BODY_HINTS = List.of(
            "关键词索引", "检索关键词", "目录", "封面", "文档说明", "版本记录", "修订记录", "更新记录");

    /** 用户明确在问关键词 / 版本 / 维护信息时，对应的元数据分块不做非正文降权 */
    private static final List<String> META_QUERY_HINTS = List.of(
            "关键词", "索引", "目录", "版本", "修订", "维护", "更新记录");

    private static final List<String> META_SECTION_HINTS = List.of(
            "关键词", "索引", "目录", "版本", "修订", "维护", "更新");

    /** 通用章节（大量 Q&A 汇总），对具体问题不如专题章节精准 */
    private static final List<String> GENERIC_SECTION_HINTS = List.of("常见问题", "faq", "问答");

    /** 安全类章节：查询出现危险信号时提高权重 */
    private static final List<String> SAFETY_HINTS = List.of("安全", "升级处理", "注意事项");

    /** 危险信号：查询本身已经出现这些词时才触发安全章节加权 */
    private static final Set<String> DANGER_TERMS = Set.of(
            "焦味", "焦糊", "异味", "冒烟", "火花", "震动", "漏电", "发热", "过热");

    /**
     * 故障主题分组：同一组内视为同义（如漏水/滴水），跨组视为不同故障。
     * 用户问“漏水”时，标题为“空调无法启动”的分块不应挤进 Top-K。
     */
    private static final List<Set<String>> FAULT_GROUPS = List.of(
            Set.of("漏水", "滴水", "渗水", "积水", "返水", "溢水"),
            Set.of("不制冷", "制冷差", "不凉", "不够凉", "制冷效果差", "制冷慢"),
            Set.of("无法启动", "不能启动", "启动不了", "开不了机", "不启动", "没反应"),
            Set.of("异响", "噪音", "响声", "声音大", "吱呀", "响不停"),
            Set.of("异味", "臭味", "焦味", "糊味"),
            Set.of("跳闸", "没电", "停电", "断电"),
            Set.of("水温", "忽冷忽热"),
            Set.of("松动", "脱落", "摇晃", "晃动"),
            Set.of("冒烟", "烧焦", "打火"),
            Set.of("结冰", "结霜"),
            Set.of("堵塞", "不出水", "排水不畅", "堵了", "堵住"),
            Set.of("不加热", "不出热水", "不出热", "不热"),
            Set.of("闪烁", "一闪一闪", "闪个不停"),
            Set.of("不亮", "灯不亮", "不发光"),
            Set.of("过热", "发烫", "烫手", "异常发热"));

    /**
     * 概念同义词组：查询命中组内任意表述时折叠为同一个概念，
     * 候选文本命中组内任意表述都算覆盖该概念。
     */
    private static final List<Set<String>> CONCEPT_GROUPS = List.of(
            Set.of("漏水", "滴水", "渗水", "积水", "返水", "溢水", "流水"),
            Set.of("堵塞", "堵了", "堵住", "不通", "排水不畅", "排水慢", "冲水无力"),
            Set.of("出水", "出水小", "出水量小", "水流小", "水流细", "水压忽高忽低"),
            Set.of("没电", "断电", "停电", "不通电"),
            Set.of("跳闸", "跳砸"),
            Set.of("无法启动", "不能启动", "启动不了", "开不了机", "不启动", "没反应"),
            Set.of("打不开", "开不了", "拧不动", "转不动", "卡住"),
            Set.of("异响", "噪音", "响声", "声音大", "吱呀", "嗡嗡响", "响不停"),
            Set.of("异味", "臭味", "焦味", "糊味", "焦糊味"),
            Set.of("不制冷", "不凉", "不凉快", "制冷差", "制冷效果差", "不够凉"),
            Set.of("不加热", "不出热水", "不出热", "不热", "不烧水"),
            Set.of("闪烁", "一闪一闪", "闪个不停", "闪"),
            Set.of("震动", "抖动", "摇晃", "晃动", "抖得厉害"),
            Set.of("过热", "发烫", "烫手", "异常发热"),
            Set.of("管理页面", "管理页", "后台页面"),
            Set.of("能连上", "连上", "连着"),
            Set.of("没网", "上不了网", "除了网", "网页打不开"));

    private static final String NOISE_CHARS =
            "的了呢吗啊吧呀着过和与及或在是有就都也很太不要会能可把被给让对从到往向跟比为之其这那哪个些点下上里外中内前后时候";

    /** 疑问 / 连接 / 语气词：不参与概念抽取与 BM25 之外的覆盖率计算 */
    private static final Set<String> STOP_TOKENS = buildStopTokens();

    /**
     * 领域词典（不含通用虚词）：最长匹配扫描查询，命中后使用词典词而非噪声 2/3-gram 作为概念。
     * 未命中任何词典词时回退到通用 2/3-gram 分词。
     */
    private static final List<String> LEXICON = buildLexicon();

    private static final Map<String, Integer> TERM_TO_GROUP = buildConceptGroupIndex();

    private static final List<Phrase> TYPO_MAP = List.of(
            new Phrase("空掉", "空调"),
            new Phrase("马桶赌", "马桶堵"),
            new Phrase("红登", "红灯"),
            new Phrase("跳砸", "跳闸"),
            new Phrase("热水气", "热水器"),
            new Phrase("漏电保户", "漏电保护"));

    /**
     * 口语 / 同义扩展：单次正则最长短语替换，保留原短语并追加空格隔离的规范词，
     * 避免跨短语边界误替换和二次展开。
     */
    private static final List<Phrase> CANONICAL_PHRASES = List.of(
            new Phrase("一会儿烫一会儿凉", "水温 忽冷忽热"),
            new Phrase("一会烫一会凉", "水温 忽冷忽热"),
            new Phrase("一会儿冷一会儿热", "水温 忽冷忽热"),
            new Phrase("忽冷忽热", "水温 忽冷忽热"),
            new Phrase("吹出来的风不凉", "不制冷"),
            new Phrase("吹出来不凉", "不制冷"),
            new Phrase("吹出来的风不冷", "不制冷"),
            new Phrase("风不凉", "不制冷"),
            new Phrase("不凉快", "不制冷"),
            new Phrase("不凉", "不制冷"),
            new Phrase("不冷", "不制冷"),
            new Phrase("一闪一闪", "闪烁"),
            new Phrase("闪一闪", "闪烁"),
            new Phrase("闪个不停", "闪烁"),
            new Phrase("晃眼睛", "闪烁 晃"),
            new Phrase("晃眼", "闪烁 晃"),
            new Phrase("连着但是上不了网", "能连上 没网 网页 打不开"),
            new Phrase("连着但上不了网", "能连上 没网 网页 打不开"),
            new Phrase("上不了网", "没网 网页 打不开"),
            new Phrase("能连上但没网", "能连上 没网"),
            new Phrase("网络不好用", "网速慢 延迟 断网 掉线 没网 路由器"),
            new Phrase("网络不好", "网速慢 延迟 断网 掉线 没网 路由器"),
            new Phrase("水有点问题", "水龙头 水管 马桶 漏水 滴水 出水 堵塞"),
            new Phrase("水有问题", "水龙头 水管 马桶 漏水 滴水 出水 堵塞"),
            new Phrase("电器用不了", "没电 跳闸 无法启动"),
            new Phrase("用不了", "没电 跳闸 无法启动"),
            new Phrase("门好像坏了", "门锁 门把手 合页 打不开 异响 脱落"),
            new Phrase("门坏了", "门锁 门把手 合页 打不开 异响 脱落"),
            new Phrase("甩干", "脱水"),
            new Phrase("抖得厉害", "震动"),
            new Phrase("抖得", "震动"),
            new Phrase("抖动", "震动"),
            new Phrase("发抖", "震动"),
            new Phrase("焦糊味", "焦味 异味"),
            new Phrase("糊味", "焦味 异味"),
            new Phrase("发烫", "过热 温度高"),
            new Phrase("烫手", "过热 温度高"),
            new Phrase("没反应", "无法启动 失灵"),
            new Phrase("不出热水", "不加热"),
            new Phrase("不加热", "不出热水"),
            new Phrase("打不开", "开不了"),
            new Phrase("不出水", "堵塞 水流小"),
            new Phrase("堵了", "堵塞"),
            new Phrase("赌了", "堵塞"),
            new Phrase("怎么弄", "怎么办"));

    private static final Map<String, String> CANONICAL_MAP;
    private static final Pattern CANONICAL_PATTERN;
    private static final Pattern FALLBACK_CHUNK_PATTERN = Pattern.compile("[a-z0-9]+|[\\u4e00-\\u9fa5]+");

    static {
        Map<String, String> canonical = new LinkedHashMap<>();
        for (Phrase phrase : CANONICAL_PHRASES) {
            canonical.put(phrase.src(), phrase.dst());
        }
        CANONICAL_MAP = Collections.unmodifiableMap(canonical);
        List<String> keys = new ArrayList<>(canonical.keySet());
        keys.sort(Comparator.comparingInt(String::length).reversed());
        CANONICAL_PATTERN = Pattern.compile(
                keys.stream().map(Pattern::quote).collect(Collectors.joining("|")));
    }

    private final RagProperties ragProperties;

    @Override
    public List<DiagnosisResult.Match> rerank(String query, List<DiagnosisResult.Match> candidates) {
        if (candidates == null || candidates.size() < 2) {
            return candidates;
        }
        String normalized = normalizeQuery(query);
        List<Set<String>> concepts = extractConcepts(normalized);
        if (concepts.isEmpty()) {
            return candidates;
        }

        int n = candidates.size();
        List<HeadingBody> candidateTexts = new ArrayList<>(n);
        List<String> bm25Texts = new ArrayList<>(n);
        for (DiagnosisResult.Match match : candidates) {
            candidateTexts.add(candidateTexts(match));
            bm25Texts.add(bm25Text(match));
        }

        double[] bm25 = Bm25Scorer.score(normalized, bm25Texts);
        double maxBm25 = 0.0;
        for (double value : bm25) {
            maxBm25 = Math.max(maxBm25, value);
        }

        List<Set<Integer>> headingMatches = new ArrayList<>(n);
        List<Set<Integer>> bodyMatches = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            HeadingBody text = candidateTexts.get(i);
            Set<Integer> heading = new HashSet<>();
            for (int j = 0; j < concepts.size(); j++) {
                if (conceptMatches(text.heading(), concepts.get(j))) {
                    heading.add(j);
                }
            }
            Set<Integer> body = new HashSet<>();
            for (int j = 0; j < concepts.size(); j++) {
                if (heading.contains(j) || conceptMatches(text.full(), concepts.get(j))) {
                    body.add(j);
                }
            }
            headingMatches.add(heading);
            bodyMatches.add(body);
        }

        int[] documentFrequency = new int[concepts.size()];
        for (int j = 0; j < concepts.size(); j++) {
            for (int i = 0; i < n; i++) {
                if (bodyMatches.get(i).contains(j)) {
                    documentFrequency[j]++;
                }
            }
        }
        int rareThreshold = Math.max(2, (int) Math.ceil(n * 0.3));
        Set<Integer> rareConcepts = new HashSet<>();
        for (int j = 0; j < concepts.size(); j++) {
            if (documentFrequency[j] > 0 && documentFrequency[j] <= rareThreshold) {
                rareConcepts.add(j);
            }
        }

        Set<Integer> queryFaults = faultGroupsOf(normalized);
        boolean danger = hasDangerSignal(normalized);
        List<Scored> scored = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            DiagnosisResult.Match match = candidates.get(i);
            int headingHits = headingMatches.get(i).size();
            int bodyHits = bodyMatches.get(i).size();
            int rareHits = 0;
            for (Integer concept : bodyMatches.get(i)) {
                if (rareConcepts.contains(concept)) {
                    rareHits++;
                }
            }
            double headingCoverage = (double) headingHits / concepts.size();
            double bodyCoverage = (double) bodyHits / concepts.size();
            double rareCoverage = rareConcepts.isEmpty()
                    ? 0.0 : (double) rareHits / rareConcepts.size();
            double lexical = maxBm25 > 0 ? clamp01(bm25[i] / maxBm25) : 0.0;
            double prior = 1.0 / (1.0 + i);
            double score = W_HEADING * headingCoverage
                    + W_BODY * bodyCoverage
                    + W_RARE * rareCoverage
                    + W_LEXICAL * lexical
                    + W_PRIOR * prior;

            // 标题直接命中概念：说明候选主题对题
            if (headingHits > 0) {
                score += 0.08;
            }
            // 正文过长时轻微衰减，避免“整章都在讲空调”的长块霸榜
            if (match.getAnswer() != null && match.getAnswer().length() > 800) {
                score *= 0.9;
            }
            if (isGenericSection(match)) {
                score *= 0.75;
            }
            boolean conflict = hasFaultConflict(match, queryFaults);
            if (conflict) {
                score *= 0.40;
            }
            if (isNonBodyChunk(match, query)) {
                score *= 0.35;
            }
            // 合成/模板化 FAQ 问题略降权，但保留其标准题竞争力
            if (isTemplateQuestion(match)) {
                score *= 0.85;
            }
            if (danger && isSafetySection(match) && !conflict) {
                score *= 1.35;
            }
            scored.add(new Scored(match, score, i));
        }
        // 同分时保留 RRF 原顺序，保证结果稳定可复现
        scored.sort(Comparator.comparingDouble(Scored::score).reversed()
                .thenComparingInt(Scored::order));
        return scored.stream().map(Scored::match).toList();
    }

    @Override
    public boolean enabled() {
        return ragProperties.isHeuristicRerankEnabled();
    }

    private String normalizeQuery(String query) {
        String text = safe(query).toLowerCase(Locale.ROOT);
        for (Phrase typo : TYPO_MAP) {
            text = text.replace(typo.src(), typo.dst());
        }
        Matcher matcher = CANONICAL_PATTERN.matcher(text);
        StringBuffer out = new StringBuffer();
        while (matcher.find()) {
            String src = matcher.group();
            String dst = CANONICAL_MAP.getOrDefault(src, "");
            matcher.appendReplacement(out, Matcher.quoteReplacement(" " + src + " " + dst + " "));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    private List<Set<String>> extractConcepts(String normalized) {
        List<Set<String>> concepts = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int i = 0;
        while (i < normalized.length()) {
            String matched = null;
            for (String word : LEXICON) {
                if (normalized.startsWith(word, i)) {
                    matched = word;
                    break;
                }
            }
            if (matched != null) {
                if (!STOP_TOKENS.contains(matched) && !allNoiseChars(matched)) {
                    Integer groupId = TERM_TO_GROUP.get(matched);
                    String key = groupId != null ? "g:" + groupId : "t:" + matched;
                    if (seen.add(key)) {
                        concepts.add(groupId != null ? CONCEPT_GROUPS.get(groupId) : Set.of(matched));
                    }
                }
                i += matched.length();
            } else {
                i++;
            }
        }
        if (!concepts.isEmpty()) {
            return concepts;
        }

        // 未命中领域词典时回退到通用分词，避免完全失去重排序能力
        Matcher matcher = FALLBACK_CHUNK_PATTERN.matcher(normalized);
        while (matcher.find()) {
            String chunk = matcher.group();
            if (chunk.matches("[a-z0-9]+")) {
                if (chunk.length() >= 3 && !STOP_TOKENS.contains(chunk)) {
                    concepts.add(Set.of(chunk));
                }
                continue;
            }
            if (chunk.length() == 1) {
                if (!isNoiseChar(chunk.charAt(0)) && !STOP_TOKENS.contains(chunk)) {
                    concepts.add(Set.of(chunk));
                }
                continue;
            }
            if (chunk.length() <= 4 && !STOP_TOKENS.contains(chunk) && seen.add(chunk)) {
                concepts.add(Set.of(chunk));
            }
            for (int width : new int[]{2, 3}) {
                if (chunk.length() < width) {
                    continue;
                }
                for (int start = 0; start <= chunk.length() - width; start++) {
                    String token = chunk.substring(start, start + width);
                    if (STOP_TOKENS.contains(token) || allNoiseChars(token)) {
                        continue;
                    }
                    if (seen.add(token)) {
                        concepts.add(Set.of(token));
                    }
                }
            }
        }
        return concepts;
    }

    private HeadingBody candidateTexts(DiagnosisResult.Match match) {
        String heading;
        String full;
        if (match != null && match.getChunkId() != null) {
            heading = safe(match.getSectionTitle()) + " " + safe(match.getQuestion());
            full = safe(match.getDocumentName()) + " " + heading + " " + safe(match.getAnswer());
        } else {
            heading = safe(match == null ? null : match.getTitle()) + " "
                    + safe(match == null ? null : match.getQuestion());
            full = heading + " " + safe(match == null ? null : match.getAnswer());
        }
        return new HeadingBody(heading.toLowerCase(Locale.ROOT), full.toLowerCase(Locale.ROOT));
    }

    private String bm25Text(DiagnosisResult.Match match) {
        if (match == null) {
            return "";
        }
        String heading;
        if (match.getChunkId() != null) {
            heading = safe(match.getDocumentName()) + " " + safe(match.getSectionTitle())
                    + " " + safe(match.getTitle()) + " " + safe(match.getQuestion());
        } else {
            heading = safe(match.getTitle()) + " " + safe(match.getQuestion());
        }
        return heading + " " + safe(match.getAnswer());
    }

    private boolean conceptMatches(String textLow, Set<String> concept) {
        for (String alt : concept) {
            if (!alt.isEmpty() && textLow.contains(alt)) {
                return true;
            }
        }
        return false;
    }

    private Set<Integer> faultGroupsOf(String text) {
        Set<Integer> out = new HashSet<>();
        if (text == null || text.isBlank()) {
            return out;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        for (int i = 0; i < FAULT_GROUPS.size(); i++) {
            for (String term : FAULT_GROUPS.get(i)) {
                if (lower.contains(term)) {
                    out.add(i);
                    break;
                }
            }
        }
        return out;
    }

    private boolean hasFaultConflict(DiagnosisResult.Match match, Set<Integer> queryFaults) {
        if (queryFaults == null || queryFaults.isEmpty() || match == null) {
            return false;
        }
        String text;
        if (match.getChunkId() == null) {
            text = safe(match.getTitle()) + " " + safe(match.getQuestion());
        } else {
            text = safe(match.getSectionTitle());
        }
        Set<Integer> sectionFaults = faultGroupsOf(text);
        if (sectionFaults.isEmpty()) {
            return false;
        }
        for (Integer group : sectionFaults) {
            if (queryFaults.contains(group)) {
                return false;
            }
        }
        return true;
    }

    private boolean hasDangerSignal(String normalizedQuery) {
        for (String term : DANGER_TERMS) {
            if (normalizedQuery.contains(term)) {
                return true;
            }
        }
        return false;
    }

    private boolean isSafetySection(DiagnosisResult.Match match) {
        if (match == null) {
            return false;
        }
        String section = safe(match.getSectionTitle()).toLowerCase(Locale.ROOT);
        for (String hint : SAFETY_HINTS) {
            if (section.contains(hint)) {
                return true;
            }
        }
        return false;
    }

    private boolean isTemplateQuestion(DiagnosisResult.Match match) {
        if (match == null || match.getChunkId() != null) {
            return false;
        }
        String question = safe(match.getQuestion());
        return question.contains("出现") && question.contains("应该怎么处理");
    }

    private boolean isGenericSection(DiagnosisResult.Match match) {
        if (match == null) {
            return false;
        }
        String section = safe(match.getSectionTitle()).toLowerCase(Locale.ROOT);
        for (String hint : GENERIC_SECTION_HINTS) {
            if (section.contains(hint)) {
                return true;
            }
        }
        return false;
    }

    private boolean isNonBodyChunk(DiagnosisResult.Match match, String query) {
        if (match == null || match.getChunkId() == null) {
            // 知识条目没有 chunkId，不参与非正文降权
            return false;
        }
        String section = safe(match.getSectionTitle()).strip();
        if (section.isBlank()) {
            return true;
        }
        String lower = section.toLowerCase(Locale.ROOT);
        boolean matched = false;
        for (String hint : NON_BODY_HINTS) {
            if (lower.contains(hint)) {
                matched = true;
                break;
            }
        }
        if (!matched) {
            return false;
        }
        // 用户明确在问关键词 / 版本维护信息时，保留对应的元数据块
        if (hasMetaIntent(query)) {
            for (String key : META_SECTION_HINTS) {
                if (lower.contains(key)) {
                    return false;
                }
            }
        }
        return true;
    }

    private boolean hasMetaIntent(String query) {
        String text = safe(query);
        for (String hint : META_QUERY_HINTS) {
            if (text.contains(hint)) {
                return true;
            }
        }
        return false;
    }

    private double clamp01(double value) {
        if (value < 0) {
            return 0;
        }
        return Math.min(value, 1.0);
    }

    private boolean isNoiseChar(char c) {
        return NOISE_CHARS.indexOf(c) >= 0;
    }

    private boolean allNoiseChars(String text) {
        if (text == null || text.isEmpty()) {
            return true;
        }
        for (int i = 0; i < text.length(); i++) {
            if (!isNoiseChar(text.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static Set<String> buildStopTokens() {
        Set<String> stop = new HashSet<>();
        Collections.addAll(stop,
                "怎么", "么办", "应该", "该怎", "如何", "什么", "为什", "怎样", "么样", "是否", "还是",
                "可以", "需要", "一下", "这个", "那个", "时候", "问题", "出现", "处理", "有点", "我们", "你们",
                "而且", "旁边", "就是", "不了", "了怎", "咋办", "了咋", "的时", "应当", "请问",
                "宿舍", "一直", "出来", "好像", "坏了", "不好", "好用", "厉害", "明显", "运行", "哪些", "一些",
                "里面", "上面", "下面", "感觉", "可能", "但是", "然后", "已经", "现在", "怎么办", "怎么弄",
                "眼睛", "不太", "舒服", "的话", "一种", "进行", "以及", "因为", "所以", "如果", "只是",
                "为什么", "么弄", "怎么处理");
        return Collections.unmodifiableSet(stop);
    }

    private static List<String> buildLexicon() {
        Set<String> all = new LinkedHashSet<>();
        for (Set<String> group : CONCEPT_GROUPS) {
            all.addAll(group);
        }
        Collections.addAll(all,
                // 设备 / 名词
                "电热水器", "热水器", "饮水机", "开水器", "热水壶", "洗衣机", "路由器", "光猫", "网线",
                "插座", "插排", "排插", "空气开关", "漏电保护器", "漏保", "电闸", "电表", "开关",
                "水龙头", "花洒", "淋浴", "洗手池", "下水道", "下水管", "地漏", "马桶", "水箱", "水管",
                "阀门", "角阀", "门锁", "门把手", "门合页", "合页", "锁舌", "钥匙", "门禁", "窗户",
                "衣柜", "抽屉", "床架", "书桌", "台灯", "灯管", "顶灯", "日光灯", "灯具", "电风扇",
                "风扇", "微波炉", "电饭煲", "电煮锅", "吹风机", "烘干机", "冰箱", "电视", "投影仪",
                "加湿器", "网络", "网速", "网页", "wifi", "校园网", "空调", "外机", "电器",
                "门", "灯", "水", "电",
                // 故障 / 动作 / 属性
                "忽冷忽热", "忽大忽小", "温度", "水温", "加热", "制冷", "制热", "降温", "不够凉",
                "脱落", "松动", "变形", "破损", "开裂", "生锈", "鼓包", "裸露", "冒烟", "打火", "跳停",
                "停机", "不转", "不工作", "不脱水", "脱水", "甩干", "失灵", "延迟", "掉线", "断网",
                "重启", "复位", "按钮", "遥控器", "电池", "原因", "排查", "报修", "维修", "安全",
                "焦糊味", "焦味", "异味", "震动", "闪烁", "过热", "发烫", "烫手", "温度高", "异常发热",
                "晃", "速度", "变慢", "速度慢", "网速慢", "冲完", "哗哗",
                // 文档 / 指南 / 流程词汇
                "文档", "版本", "维护", "建议", "填写", "信息", "关键词", "检索", "索引", "目录", "封面",
                "说明", "注意事项", "升级", "步骤", "检查", "判断", "快速", "故障", "常见",
                "指南", "清洁", "清洗", "拆开", "外壳", "内部", "学生", "自己", "正常", "异常",
                "室内机", "出风口", "滤网", "模式", "制冷效果", "运行", "开机", "关机", "拔掉",
                "远离", "电气", "制冷系统", "高处", "报修渠道", "正式", "联系", "宿管",
                "管理人员", "焦糊", "明显", "继续", "开着", "准备", "材料", "评价", "收费",
                "预约", "取消", "改约", "催单", "照片", "紧急联系人");
        List<String> sorted = all.stream()
                .map(word -> word.toLowerCase(Locale.ROOT))
                .distinct()
                .sorted(Comparator.comparingInt(String::length).reversed())
                .collect(Collectors.toList());
        return Collections.unmodifiableList(sorted);
    }

    private static Map<String, Integer> buildConceptGroupIndex() {
        Map<String, Integer> index = new HashMap<>();
        for (int i = 0; i < CONCEPT_GROUPS.size(); i++) {
            for (String term : CONCEPT_GROUPS.get(i)) {
                index.putIfAbsent(term.toLowerCase(Locale.ROOT), i);
            }
        }
        return Collections.unmodifiableMap(index);
    }

    private String safe(String text) {
        return text == null ? "" : text;
    }

    private record Phrase(String src, String dst) {
    }

    private record HeadingBody(String heading, String full) {
    }

    private record Scored(DiagnosisResult.Match match, double score, int order) {
    }
}
