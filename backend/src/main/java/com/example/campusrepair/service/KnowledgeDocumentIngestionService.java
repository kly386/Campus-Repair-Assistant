package com.example.campusrepair.service;

import com.example.campusrepair.entity.KbIngestionTask;

import java.util.List;

/**
 * 文档解析编排：下载原始文件 -> 解析 -> 清洗分块 -> 落库。
 *
 * <p>异步入口用于上传后自动触发；同步入口便于测试与失败重试。
 * 解析失败时文档置 FAILED、任务记 error_message，不抛给调用方（异步场景）。</p>
 */
public interface KnowledgeDocumentIngestionService {

    /** 提交异步解析任务；同一文档同一版本重复提交由幂等键与数据库抢占保护 */
    KbIngestionTask submitParse(Long documentId);

    /** 同步执行解析 + 分块 + 落库（测试、重试、后台任务调用） */
    void parseAndChunk(Long documentId);

    /** 后台恢复已抢占的任务（由恢复调度器调用，复用现有执行器） */
    void submitRecoveredTask(Long taskId, String workerId);

    /** 分块预览：按 chunk_index 升序 */
    List<com.example.campusrepair.entity.KbDocumentChunk> listChunks(Long documentId);
}
