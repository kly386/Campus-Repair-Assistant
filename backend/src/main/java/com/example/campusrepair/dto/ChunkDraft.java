package com.example.campusrepair.dto;

import lombok.Data;

/**
 * 分块草稿：分块服务输出、入库前尚未分配 id 的 chunk。
 */
@Data
public class ChunkDraft {

    private String content;

    /** SHA-256（清洗后内容），用于幂等 upsert 与重复块判定 */
    private String contentHash;

    private Integer pageNumber;

    private String sectionTitle;

    /** 估算 token 数（中文按字、英文按词） */
    private Integer tokenCount;
}
