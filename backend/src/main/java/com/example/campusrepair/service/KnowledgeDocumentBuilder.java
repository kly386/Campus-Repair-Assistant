package com.example.campusrepair.service;

import com.example.campusrepair.entity.KnowledgeBase;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * 知识库向量化文本构建器
 *
 * @Description 将结构化知识条目转为稳定、可重复的 Embedding 输入文本。
 *              只包含检索相关的短字段（设备/故障/标题/标准问题/关键词/同义表达/规范化现象），
 *              不无差别拼接长篇 answer 和操作步骤，避免向量噪声。
 *              属于 knowledge_base（结构化条目）向量化链路，与文档入库管道的 ChunkDraft 内容构建相互独立。
 * @Author 闵娟
 * @Date 2026-12-01
 * @Version 1.0
 */
@Component
@RequiredArgsConstructor
public class KnowledgeDocumentBuilder {

    private final ObjectMapper objectMapper;

    /**
     * 构建向量化输入文本：按固定顺序拼接检索相关短字段，LinkedHashSet 去重并跳过空值。
     * 字段顺序稳定，保证同一知识条目多次构建得到完全相同的 Embedding 输入（可复现）。
     *
     * @param kb 知识条目，null 返回空串
     * @return 以单个空格连接的文本
     */
    public String build(KnowledgeBase kb) {
        if (kb == null) {
            return "";
        }
        LinkedHashSet<String> parts = new LinkedHashSet<>();
        add(parts, kb.getEquipmentType());
        add(parts, kb.getFaultType());
        add(parts, kb.getTitle());
        add(parts, kb.getQuestion());
        add(parts, kb.getKeyword());
        add(parts, kb.getSymptom());
        for (String s : readJsonList(kb.getSynonyms())) {
            add(parts, s);
        }
        return String.join(" ", parts);
    }

    /** 追加一个字段：去首尾空白，空值/空白跳过，重复值由 LinkedHashSet 去除 */
    private void add(LinkedHashSet<String> parts, String value) {
        if (value == null) {
            return;
        }
        String t = value.trim();
        if (!t.isEmpty()) {
            parts.add(t);
        }
    }

    /** 解析 synonyms 的 JSON 数组；为空或格式异常一律返回空列表（解析失败不阻断向量化） */
    private List<String> readJsonList(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            List<String> list = objectMapper.readValue(json, new TypeReference<List<String>>() {});
            return list == null ? List.of() : list;
        } catch (Exception ignored) {
            return List.of();
        }
    }
}
