package com.example.campusrepair.entity;

import jakarta.persistence.*;
import lombok.Data;
import java.math.BigDecimal;
import java.time.LocalDateTime;

@Entity
@Table(name = "knowledge_retrieval_log")
@Data
public class KnowledgeRetrievalLog {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "user_id")
    private Long userId;
    @Column(name = "conversation_id", length = 64)
    private String conversationId;
    @Column(name = "diagnosis_session_id")
    private Long diagnosisSessionId;
    @Column(name = "query_text", columnDefinition = "TEXT", nullable = false)
    private String queryText;
    @Column(name = "rewritten_query", columnDefinition = "TEXT")
    private String rewrittenQuery;
    @Column(name = "search_mode", length = 30)
    private String searchMode;
    @Column(name = "top_k")
    private Integer topK;
    @Column(name = "bm25_hits", columnDefinition = "JSON")
    private String bm25Hits;
    @Column(name = "vector_hits", columnDefinition = "JSON")
    private String vectorHits;
    @Column(name = "fused_hits", columnDefinition = "JSON")
    private String fusedHits;
    @Column(name = "reranked_hits", columnDefinition = "JSON")
    private String rerankedHits;
    @Column(name = "final_hits", columnDefinition = "JSON")
    private String finalHits;
    @Column(name = "answer_preview", length = 500)
    private String answerPreview;
    @Column(name = "confidence_score", precision = 6, scale = 4)
    private BigDecimal confidenceScore;
    @Column(name = "has_reliable_evidence", nullable = false)
    private Boolean hasReliableEvidence;
    @Column(name = "latency_ms")
    private Integer latencyMs;
    @Column(name = "model_latency_ms")
    private Integer modelLatencyMs;
    @Column(name = "error_message", length = 500)
    private String errorMessage;
    @Column(name = "gmt_create")
    private LocalDateTime gmtCreate;
}
