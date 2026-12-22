package com.example.campusrepair.dto;

import lombok.Data;

import java.util.List;

/**
 * 检索效果测试响应
 *
 * @Description 展示实际搜索模式、模型、阈值和候选结果；LIKE 降级时 similarity 为 null。
 *
 * <p>hits 始终是“最终返回给调用方的候选”（混合模式下为重排序后按 topK 截断的结果）；
 * vectorHits / bm25Hits / fusedHits 是各阶段的中间快照，仅混合模式填充，便于管理员对比各通道贡献。
 */
@Data
public class RetrievalTestResponse {
    /** 本次实际使用的检索模式：VECTOR / LIKE / CHROMA / HYBRID_RRF / TEST_HYBRID 等 */
    private String searchMode;
    /** 当前索引使用的 embedding 模型名 */
    private String embeddingModel;
    /** 相似度阈值（来自 KnowledgeVectorCache.minSimilarity），低于该值的向量候选视为未命中 */
    private Double threshold;
    /** 实际生效的返回条数（服务端已钳制到 1~20） */
    private Integer topK;
    /** 最终候选（非混合模式为旧链路结果；混合模式为重排序 + 截断后的结果） */
    private List<Hit> hits;

    /** 第2阶段检索来源：VECTOR / LIKE / BM25 / CHROMA / HYBRID 等 */
    private List<Hit> bm25Hits;
    /** 向量通道召回的原始候选（未融合、未重排） */
    private List<Hit> vectorHits;
    /** RRF 融合后的候选（尚未重排序截断） */
    private List<Hit> fusedHits;
    /** 补充说明：生产模式提示或测试失败原因（英文，接口原样返回） */
    private String note;

    /**
     * 单条候选命中：similarity 为原始向量相似度，rankScore 为本阶段排序分
     * （BM25 分 / RRF 融合分，与相似度量纲不同，仅用于展示比较）。
     */
    @Data
    public static class Hit {
        /** 知识条目 ID（文档分块候选该字段为 null，见 source 与服务端组装逻辑） */
        private Long knowledgeId;
        private String title;
        private String question;
        private Long categoryId;
        /** 原始向量相似度；LIKE / BM25 降级或非向量来源时为 null */
        private Double similarity;
        /** 本阶段排序分（融合/重排后的分数），与 similarity 不是同一量纲 */
        private Double rankScore;
        /** 是否通过相似度阈值；仅向量来源有值，其余来源为 null */
        private Boolean passedThreshold;
        /** 是否被真正选用（旧链路中用于区分“过阈值但被截断”的候选） */
        private Boolean selected;
        private String source; // VECTOR / LIKE / KEYWORD_REVERSE
    }
}
