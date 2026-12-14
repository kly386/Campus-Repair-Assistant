package com.example.campusrepair.service.rag;

import com.example.campusrepair.dto.DiagnosisResult;
import java.util.List;

/**
 * Reranker 可插拔接口。无配置/未启用时使用 Noop 实现。
 */
public interface Reranker {
    List<DiagnosisResult.Match> rerank(String query, List<DiagnosisResult.Match> candidates);
    boolean enabled();
}
