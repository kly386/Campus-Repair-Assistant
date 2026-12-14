package com.example.campusrepair.dto;

import lombok.Data;

import java.util.List;

/**
 * 检索效果测试响应
 *
 * @Description 展示实际搜索模式、模型、阈值和候选结果；LIKE 降级时 similarity 为 null。
 */
@Data
public class RetrievalTestResponse {
    private String searchMode;
    private String embeddingModel;
    private Double threshold;
    private Integer topK;
    private List<Hit> hits;

    /** 第2阶段检索来源：VECTOR / LIKE / BM25 / CHROMA / HYBRID 等 */
    private List<Hit> bm25Hits;
    private List<Hit> vectorHits;
    private List<Hit> fusedHits;
    private String note;

    @Data
    public static class Hit {
        private Long knowledgeId;
        private String title;
        private String question;
        private Long categoryId;
        private Double similarity;
        private Double rankScore;
        private Boolean passedThreshold;
        private Boolean selected;
        private String source; // VECTOR / LIKE / KEYWORD_REVERSE
    }
}
