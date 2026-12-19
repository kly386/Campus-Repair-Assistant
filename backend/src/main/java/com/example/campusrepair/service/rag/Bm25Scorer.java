package com.example.campusrepair.service.rag;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 轻量 BM25 打分与中英文混合分词。
 *
 * <p>中文无分词器场景用 2-gram + 词块兜底，与现有知识库 BM25 口径保持一致；
 * 供文档分块 BM25 与后续统一检索复用。
 */
public final class Bm25Scorer {

    private static final double K1 = 1.2;
    private static final double B = 0.75;

    private Bm25Scorer() {
    }

    /** 分词：小写化、按非字母数字/中文切分，中文长词追加 2-gram */
    public static List<String> tokenize(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        String cleaned = text.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9\\u4e00-\\u9fa5]+", " ");
        String[] parts = cleaned.trim().split("\\s+");
        List<String> out = new ArrayList<>();
        for (String part : parts) {
            if (part.isBlank()) {
                continue;
            }
            if (part.matches(".*[\\u4e00-\\u9fa5].*")) {
                if (part.length() > 2) {
                    for (int i = 0; i < part.length() - 1; i++) {
                        out.add(part.substring(i, i + 2));
                    }
                }
                out.add(part);
            } else {
                out.add(part);
            }
        }
        return out;
    }

    /**
     * 对候选文档打分，返回与 docs 等长的分数数组（未命中为 0）。
     */
    public static double[] score(String query, List<String> docs) {
        List<String> queryTokens = tokenize(query);
        if (queryTokens.isEmpty() || docs == null || docs.isEmpty()) {
            return new double[docs == null ? 0 : docs.size()];
        }
        List<List<String>> docTokens = new ArrayList<>(docs.size());
        int totalLength = 0;
        for (String doc : docs) {
            List<String> tokens = tokenize(doc);
            docTokens.add(tokens);
            totalLength += tokens.size();
        }
        double avgLength = docs.isEmpty() ? 0 : (double) totalLength / docs.size();

        Map<String, Integer> documentFrequency = new HashMap<>();
        for (List<String> tokens : docTokens) {
            Set<String> unique = new HashSet<>(tokens);
            for (String token : queryTokens) {
                if (unique.contains(token)) {
                    documentFrequency.merge(token, 1, Integer::sum);
                }
            }
        }

        int n = Math.max(1, docs.size());
        double[] scores = new double[docs.size()];
        for (int i = 0; i < docTokens.size(); i++) {
            List<String> tokens = docTokens.get(i);
            if (tokens.isEmpty()) {
                continue;
            }
            Map<String, Integer> termFrequency = new HashMap<>();
            for (String token : tokens) {
                termFrequency.merge(token, 1, Integer::sum);
            }
            double score = 0;
            for (String token : queryTokens) {
                int tf = termFrequency.getOrDefault(token, 0);
                if (tf == 0) {
                    continue;
                }
                int df = documentFrequency.getOrDefault(token, 1);
                double idf = Math.log(1.0 + (n - df + 0.5) / (df + 0.5));
                double denominator = tf + K1 * (1 - B + B * tokens.size() / Math.max(1.0, avgLength));
                score += idf * (tf * (K1 + 1)) / denominator;
            }
            scores[i] = score;
        }
        return scores;
    }
}
