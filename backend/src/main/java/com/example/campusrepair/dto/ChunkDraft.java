package com.example.campusrepair.dto;

import lombok.Data;

/**
 * 分块草稿：分块服务输出、入库前尚未分配 id 的 chunk。
 *
 * <p>是解析器与 kb_document_chunk 入库之间的中间对象：先由分块切分并填好
 * contentHash / tokenCount 等元信息，入库成功后才获得 chunkId 与向量 ID。
 */
@Data
public class ChunkDraft {

    /** 分块正文（清洗后的文本） */
    private String content;

    /** SHA-256（清洗后内容），用于幂等 upsert 与重复块判定 */
    private String contentHash;

    /** 页码（解析过程未给出页码时为 null） */
    private Integer pageNumber;

    /** 所属章节标题（无章节结构时为 null，入库时截断 255 字符） */
    private String sectionTitle;

    /** 估算 token 数（中文按字、英文按词） */
    private Integer tokenCount;
}
