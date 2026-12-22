package com.example.campusrepair.dto;

import lombok.Data;

import java.util.List;

/**
 * 自助诊断问答结果
 *
 * 链路位置：KnowledgeService.ask 完成检索后填初值（answer / matches / searchMode），
 * DiagnosisEngine 再补充诊断扩展字段（diagnosisMode / pendingQuestion / evidence 等），
 * 最终既作为 SSE meta/done 事件的字段来源，也序列化进 AI 会话的 structuredData
 * 供下一轮恢复追问状态；文档分块命中时 Match.id 为 null，须用 sourceType+chunkId 追踪来源。
 *
 * @Description 一次 RAG 提问的返回：命中的知识条目（按相似度/相关性排序）、
 *              组织好的答案文本、会话 ID，以及报修接力需要的类别与紧急等级。
 *              similarity 为空表示本次走的是 LIKE 降级检索。
 * @Author 闵娟
 * @Date 2026-11-17
 * @Version 1.2
 */
@Data
public class DiagnosisResult {

    /** 本次问答会话 ID（反馈"是否解决"时回传） */
    private Long sessionId;

    /** 多轮对话 ID（前端生成，同一会话的多轮提问共用一个） */
    private String conversationId;

    /** 答案文本：向量模式为 Top-1 条目答案；LLM 生成模式为模型组织文本（扩展点） */
    private String answer;

    /** 使用的检索方式：VECTOR=向量语义检索 / LIKE=关键词降级 */
    private String searchMode;

    /** Top-1 命中条目的故障类别 ID，报修接力时带给 Repair.vue */
    private Long categoryId;

    /** 诊断结论紧急等级：HIGH / NORMAL，由关键词规则推导，不让模型生成 */
    private String emergencyLevel;

    /** 命中的知识条目（最多 3 条，按相关性排序） */
    private List<Match> matches;

    /* ---------- Phase 4 混合式诊断扩展（向后兼容，可空） ---------- */

    /** 诊断模式：KNOWLEDGE_QA / GUIDED_DIAGNOSIS / OPERATION_GUIDANCE / REPAIR_REDIRECT */
    private String diagnosisMode;

    /** 置信度等级：HIGH / MEDIUM / LOW / NONE */
    private String confidenceLevel;

    /** 置信度分数（通常为 Top-1 相似度；LIKE/无命中时可空） */
    private Double confidenceScore;

    /** 下一步动作建议：ANSWER / ASK_QUESTION / GUIDE_OPERATION / REDIRECT_REPAIR */
    private String nextAction;

    /** 本轮追问（若有，只问一个关键问题） */
    private String pendingQuestion;

    /** 证据摘要（知识来源/命中依据） */
    private List<Evidence> evidence;

    @Data
    public static class Match {
        private Long id;
        private String title;
        private String question;
        private String answer;
        private Long helpful;
        /** 命中条目的故障类别 ID */
        private Long categoryId;
        /** 相似度 0~1（LIKE 降级时为 null） */
        private Double similarity;

        /* ---------- 来源追踪（文档分块入库后新增，可空） ---------- */

        /** 来源类型：KNOWLEDGE_BASE / DOCUMENT_CHUNK */
        private String sourceType;
        /** 文档分块 ID（sourceType=DOCUMENT_CHUNK 时有值） */
        private Long chunkId;
        /** 文档 ID（sourceType=DOCUMENT_CHUNK 时有值） */
        private Long documentId;
        /** 文档名 */
        private String documentName;
        /** 页码（PDF 可得） */
        private Integer pageNumber;
        /** 章节标题（DOCX 可） */
        private String sectionTitle;
    }

    @Data
    public static class Evidence {
        private Long knowledgeId;
        private String title;
        private String sourceType; // KNOWLEDGE_BASE / DOCUMENT_CHUNK
        private Double similarity;
        private String snippet;

        /* ---------- 文档来源追踪（可空） ---------- */
        private Long chunkId;
        private Long documentId;
        private String documentName;
        private Integer pageNumber;
        private String sectionTitle;
    }
}
