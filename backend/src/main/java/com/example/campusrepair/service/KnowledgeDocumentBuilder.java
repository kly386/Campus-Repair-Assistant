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
 * @Author 闵娟
 * @Date 2026-12-01
 * @Version 1.0
 */
@Component
@RequiredArgsConstructor
public class KnowledgeDocumentBuilder {

    private final ObjectMapper objectMapper;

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

    private void add(LinkedHashSet<String> parts, String value) {
        if (value == null) {
            return;
        }
        String t = value.trim();
        if (!t.isEmpty()) {
            parts.add(t);
        }
    }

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
