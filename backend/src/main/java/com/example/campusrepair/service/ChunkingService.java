package com.example.campusrepair.service;

import com.example.campusrepair.dto.ChunkDraft;
import com.example.campusrepair.dto.ParsedDocument;

import java.util.List;

/**
 * 文本清洗与分块（V1 文档解析链路第 4 步）。
 *
 * <p>输入解析器输出的页/章节片段，输出去页眉页脚、按语义边界切分、带重叠与来源元数据的草稿。
 * 不做持久化。
 *
 * <p>由 KnowledgeDocumentIngestionServiceImpl 在解析成功后调用；返回空视为解析失败（抛
 * DocumentParseException），非空草稿由调用方替换式写入 kb_document_chunk（review_status=PENDING）。
 */
public interface ChunkingService {

    /**
     * 清洗并分块。
     *
     * @param parsedDocument 解析结果
     * @return 有序分块草稿，可能为空
     */
    List<ChunkDraft> chunk(ParsedDocument parsedDocument);
}
