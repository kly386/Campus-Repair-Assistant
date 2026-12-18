package com.example.campusrepair.service.rag;

import com.example.campusrepair.entity.KbDocument;
import com.example.campusrepair.entity.KbDocumentChunk;
import com.example.campusrepair.entity.KnowledgeBase;
import lombok.Data;

/**
 * 统一检索结果（知识条目 / 文档分块）。
 *
 * <p>四路召回（知识向量、文档向量、知识 BM25、文档 BM25）都转成本结构后用 docKey 去重，
 * 再做 RRF 融合；docKey 形如 kb:{id} / chunk:{id}，两类数据模型不同但共享排序流程。
 */
@Data
public class RetrievedDoc {

    public static final String TYPE_KNOWLEDGE = "KNOWLEDGE";
    public static final String TYPE_DOCUMENT = "DOCUMENT";

    /** 融合主键：kb:{knowledgeId} 或 chunk:{chunkId} */
    private String docKey;

    /** KNOWLEDGE / DOCUMENT */
    private String sourceType;

    private Long knowledgeId;

    private Long chunkId;

    private Long documentId;

    private String documentName;

    private Integer pageNumber;

    private String sectionTitle;

    private String title;

    private String question;

    private String answer;

    private Long categoryId;

    /** 通道来源：CHROMA / VECTOR / BM25 / LIKE / RRF / RERANK */
    private String source;

    /** 通道原始分（BM25 分或向量相似度） */
    private double score;

    /** 向量余弦相似度；BM25/LIKE 命中为 null */
    private Double vectorSimilarity;

    public static RetrievedDoc fromKnowledge(KnowledgeBase kb) {
        RetrievedDoc doc = new RetrievedDoc();
        Long id = kb == null ? null : kb.getId();
        doc.setDocKey("kb:" + id);
        doc.setSourceType(TYPE_KNOWLEDGE);
        doc.setKnowledgeId(id);
        if (kb != null) {
            doc.setTitle(kb.getTitle());
            doc.setQuestion(kb.getQuestion());
            doc.setAnswer(kb.getAnswer());
            doc.setCategoryId(kb.getCategoryId());
        }
        return doc;
    }

    public static RetrievedDoc fromChunk(KbDocument document, KbDocumentChunk chunk) {
        RetrievedDoc doc = new RetrievedDoc();
        doc.setDocKey("chunk:" + chunk.getId());
        doc.setSourceType(TYPE_DOCUMENT);
        doc.setChunkId(chunk.getId());
        doc.setDocumentId(document.getId());
        doc.setDocumentName(document.getDocumentName());
        doc.setPageNumber(chunk.getPageNumber());
        doc.setSectionTitle(chunk.getSectionTitle());
        doc.setTitle(document.getDocumentName());
        doc.setQuestion(chunk.getSectionTitle());
        doc.setAnswer(contentOf(chunk));
        doc.setCategoryId(document.getCategoryId());
        return doc;
    }

    public static String contentOf(KbDocumentChunk chunk) {
        if (chunk == null) {
            return "";
        }
        String edited = chunk.getEditedContent();
        return edited != null && !edited.isBlank() ? edited : chunk.getChunkContent();
    }

    public boolean isDocument() {
        return TYPE_DOCUMENT.equals(sourceType);
    }
}
