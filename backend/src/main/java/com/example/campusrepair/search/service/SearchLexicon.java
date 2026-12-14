package com.example.campusrepair.search.service;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 校园维修领域词库。
 *
 * <p>它承担三件事：</p>
 * <ol>
 *   <li>错别字纠正：把"热氺器/路游器/空掉"等常见输入改回标准词；</li>
 *   <li>语义扩展：把"渗水/滴水"归到"漏水"概念，弥补没有外部 Embedding key 时的召回；</li>
 *   <li>本地哈希向量：把领域概念映射到固定维度，保证无 key 也能演示 ES kNN。</li>
 * </ol>
 */
@Component
public class SearchLexicon {

    /** 错别字 -> 标准词。按 key 长度倒序替换，避免短词先命中破坏长词。 */
    private static final Map<String, String> CORRECTIONS = new LinkedHashMap<>();

    /** 标准概念 -> 口语/近义词。 */
    private static final Map<String, List<String>> SYNONYMS = new LinkedHashMap<>();

    /** 近义词 -> 概念，用于本地向量把同义文本映射到同一维。 */
    private static final Map<String, String> CONCEPT_OF = new LinkedHashMap<>();

    static {
        CORRECTIONS.put("热氺器", "热水器");
        CORRECTIONS.put("热书器", "热水器");
        CORRECTIONS.put("热水哭", "热水器");
        CORRECTIONS.put("热睡器", "热水器");
        CORRECTIONS.put("路游器", "路由器");
        CORRECTIONS.put("路由哭", "路由器");
        CORRECTIONS.put("路油器", "路由器");
        CORRECTIONS.put("空掉", "空调");
        CORRECTIONS.put("空凋", "空调");
        CORRECTIONS.put("漏税", "漏水");
        CORRECTIONS.put("漏谁", "漏水");
        CORRECTIONS.put("搂水", "漏水");
        CORRECTIONS.put("水笼头", "水龙头");
        CORRECTIONS.put("水龙投", "水龙头");
        CORRECTIONS.put("灯跑", "灯泡");
        CORRECTIONS.put("灯炮", "灯泡");
        CORRECTIONS.put("插坐", "插座");
        CORRECTIONS.put("查座", "插座");
        CORRECTIONS.put("马统", "马桶");
        CORRECTIONS.put("马捅", "马桶");
        CORRECTIONS.put("门索", "门锁");
        CORRECTIONS.put("门所", "门锁");
        CORRECTIONS.put("跳杂", "跳闸");
        CORRECTIONS.put("跳扎", "跳闸");
        CORRECTIONS.put("断王", "断网");
        CORRECTIONS.put("断忘", "断网");
        CORRECTIONS.put("宿社", "宿舍");
        CORRECTIONS.put("宿舌", "宿舍");

        SYNONYMS.put("漏水", List.of("渗水", "滴水", "积水", "爆管", "水管", "水龙头"));
        SYNONYMS.put("热水器", List.of("洗澡", "淋浴", "水温", "加热", "忽冷忽热"));
        SYNONYMS.put("空调", List.of("制冷", "不凉", "外机", "遥控器", "制热"));
        SYNONYMS.put("路由器", List.of("网络", "wifi", "无线网", "断网", "连不上", "网速"));
        SYNONYMS.put("灯泡", List.of("灯管", "照明", "不亮", "灯光"));
        SYNONYMS.put("门锁", List.of("门", "锁", "钥匙", "打不开", "门禁"));
        SYNONYMS.put("插座", List.of("插线板", "电源", "没电", "通电"));
        SYNONYMS.put("马桶", List.of("厕所", "卫生间", "堵塞", "冲水", "返味"));
        SYNONYMS.put("跳闸", List.of("断电", "没电", "电闸", "空气开关", "短路"));
        SYNONYMS.put("噪音", List.of("异响", "响", "吵", "嗡嗡"));
        SYNONYMS.put("维修", List.of("报修", "修理", "故障", "坏了"));

        SYNONYMS.forEach((concept, words) -> {
            CONCEPT_OF.put(concept, concept);
            words.forEach(word -> CONCEPT_OF.put(word, concept));
        });
    }

    /** 错别字纠正结果。 */
    public record Correction(String original, String corrected, boolean changed,
                             List<String> hitWords) {
    }

    public Correction correct(String query) {
        if (query == null || query.isBlank()) {
            return new Correction(query, query, false, List.of());
        }
        String corrected = query;
        List<String> hits = new ArrayList<>();
        List<String> keys = CORRECTIONS.keySet().stream()
                .sorted(Comparator.comparingInt(String::length).reversed())
                .toList();
        for (String wrong : keys) {
            if (corrected.contains(wrong)) {
                corrected = corrected.replace(wrong, CORRECTIONS.get(wrong));
                hits.add(wrong + "→" + CORRECTIONS.get(wrong));
            }
        }
        return new Correction(query, corrected, !corrected.equals(query), hits);
    }

    /** 语义扩展：原词 + 命中的概念 + 同义词，用于 ES 的 lexical fallback 查询。 */
    public List<String> expand(String query) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        String lower = query.toLowerCase(Locale.ROOT);
        Set<String> words = new LinkedHashSet<>();
        words.add(query);
        SYNONYMS.forEach((concept, synonyms) -> {
            boolean hit = lower.contains(concept);
            if (!hit) {
                for (String synonym : synonyms) {
                    if (lower.contains(synonym.toLowerCase(Locale.ROOT))) {
                        hit = true;
                        break;
                    }
                }
            }
            if (hit) {
                words.add(concept);
                words.addAll(synonyms);
            }
        });
        return new ArrayList<>(words);
    }

    /**
     * 取出文本中的领域概念 token。没有外部 Embedding 时，本地向量用这些 token
     * 做哈希，因此"洗澡水不热"和"热水器不加热"会共享"热水器"维度。
     */
    public List<String> conceptTokens(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        String lower = text.toLowerCase(Locale.ROOT);
        Set<String> tokens = new LinkedHashSet<>();
        // 原始字符与二元组，保留字面相似度
        String normalized = lower.replaceAll("\\s+", "");
        for (int i = 0; i < normalized.length(); i++) {
            tokens.add("c:" + normalized.charAt(i));
            if (i + 1 < normalized.length()) {
                tokens.add("b:" + normalized.substring(i, i + 2));
            }
        }
        // 领域概念：同义词全部折叠到标准概念
        CONCEPT_OF.forEach((word, concept) -> {
            if (lower.contains(word)) {
                tokens.add("k:" + concept);
            }
        });
        return new ArrayList<>(tokens);
    }

    /** 供测试/调试查看纠正词典。 */
    public Map<String, String> corrections() {
        return Map.copyOf(CORRECTIONS);
    }

    /** 供测试/调试查看同义词。 */
    public Map<String, List<String>> synonyms() {
        return Map.copyOf(SYNONYMS);
    }

    /** 简单分词，供关键词高亮/说明使用。 */
    public List<String> split(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        return Arrays.stream(text.split("[,，、;；\\s]+"))
                .map(String::trim)
                .filter(word -> !word.isEmpty())
                .toList();
    }
}
