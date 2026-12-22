package com.example.campusrepair.entity;

import jakarta.persistence.*;
import lombok.Data;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 知识检索过程日志（RAG 检索可观测性）。
 *
 * <p>每次诊断问答或检索测试落一行，记录原始问题、实际使用的检索模式，
 * 以及各召回通道（BM25 / 向量 / RRF 融合 / 重排 / 最终返回）的命中快照与耗时，
 * 供管理端检索调试、性能统计和"为什么没命中"排查。
 * 该日志写入失败不阻断检索主流程（服务层 logSafe 吞掉异常）。
 */
@Entity
@Table(name = "knowledge_retrieval_log")
@Data
public class KnowledgeRetrievalLog {

    /** 主键 ID（数据库自增） */
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** 发起检索的用户 ID（逻辑关联 user.id；管理端检索测试无用户时为空） */
    @Column(name = "user_id")
    private Long userId;

    /** 多轮对话 ID，与 diagnosis_session.conversation_id 对应（检索测试为空） */
    @Column(name = "conversation_id", length = 64)
    private String conversationId;

    /** 关联的诊断会话 ID（逻辑关联 diagnosis_session.id；检索测试为空） */
    @Column(name = "diagnosis_session_id")
    private Long diagnosisSessionId;

    /** 原始检索问题文本 */
    @Column(name = "query_text", columnDefinition = "TEXT", nullable = false)
    private String queryText;

    /** 查询改写后的文本（预留字段，当前代码尚未写入） */
    @Column(name = "rewritten_query", columnDefinition = "TEXT")
    private String rewrittenQuery;

    /** 本次实际使用的检索模式：HYBRID_RRF / HYBRID_CHROMA_RRF / HYBRID_VECTOR_ONLY / CHROMA_VECTOR / LIKE / VECTOR / VECTOR_LOW / EMPTY / FALLBACK_LEGACY / TEST_HYBRID 等 */
    @Column(name = "search_mode", length = 30)
    private String searchMode;

    /** 本次请求返回的最终候选条数（混合链路取 finalTopK，测试取请求值） */
    @Column(name = "top_k")
    private Integer topK;

    /** BM25 通道的原始命中快照（JSON 数组，含知识条目与文档分块两路） */
    @Column(name = "bm25_hits", columnDefinition = "JSON")
    private String bm25Hits;

    /** 向量通道的原始命中快照（JSON 数组，含 LIKE 兜底命中） */
    @Column(name = "vector_hits", columnDefinition = "JSON")
    private String vectorHits;

    /** RRF 融合后的候选快照（JSON 数组，重排序前的完整候选集） */
    @Column(name = "fused_hits", columnDefinition = "JSON")
    private String fusedHits;

    /** 重排序后的候选快照（JSON 数组，截断为 Top-K 之前） */
    @Column(name = "reranked_hits", columnDefinition = "JSON")
    private String rerankedHits;

    /** 最终返回给上层的候选快照（JSON 数组，即实际参与作答的知识） */
    @Column(name = "final_hits", columnDefinition = "JSON")
    private String finalHits;

    /** 答案摘要预览（预留字段，当前代码尚未写入） */
    @Column(name = "answer_preview", length = 500)
    private String answerPreview;

    /** 检索置信分（取融合候选的最高得分；仅混合检索链路写入，其余场景为空） */
    @Column(name = "confidence_score", precision = 6, scale = 4)
    private BigDecimal confidenceScore;

    /** 是否拿到了可靠证据：true=最终有候选命中，false=空手而归（供统计与排查用） */
    @Column(name = "has_reliable_evidence", nullable = false)
    private Boolean hasReliableEvidence;

    /** 检索链路总耗时（毫秒，不含大模型生成） */
    @Column(name = "latency_ms")
    private Integer latencyMs;

    /** 大模型调用耗时（毫秒，预留字段，当前代码尚未写入） */
    @Column(name = "model_latency_ms")
    private Integer modelLatencyMs;

    /** 检索异常信息（混合检索失败回退旧链路时记录，正常为空） */
    @Column(name = "error_message", length = 500)
    private String errorMessage;

    /** 日志写入时间 */
    @Column(name = "gmt_create")
    private LocalDateTime gmtCreate;
}
