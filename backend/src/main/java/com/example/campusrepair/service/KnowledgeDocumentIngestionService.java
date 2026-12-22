package com.example.campusrepair.service;

import com.example.campusrepair.entity.KbIngestionTask;

import java.util.List;

/**
 * 文档解析编排：下载原始文件 -> 解析 -> 清洗分块 -> 落库。
 *
 * <p>异步入口用于上传后自动触发；同步入口便于测试与失败重试。
 * 解析失败时文档置 FAILED、任务记 error_message，不抛给调用方（异步场景）。</p>
 *
 * <p>位于入库管道第 2~3 步（解析 + 分块落库）：从 MinIO 下载原件，PDF/DOCX/TXT 解析，
 * 交给 ChunkingService 分块后替换式写 kb_document_chunk。任务状态沿
 * WAITING → PROCESSING → SUCCESS/FAILED 流转，幂等键为 parse:文档:版本，重复提交由
 * 数据库唯一键 + 原子抢占（claimWaiting）保护；心跳超时的卡死任务由 KbIngestionTaskRecoveryJob 恢复。
 */
public interface KnowledgeDocumentIngestionService {

    /**
     * 提交异步解析任务；同一文档同一版本重复提交由幂等键与数据库抢占保护
     *
     * @param documentId 文档 id
     * @return 对应的 kb_ingestion_task（已存在则复用）；文档不存在返回 null
     * @throws ResponseStatusException 409 文档当前状态不可解析（仅 UPLOADED/FAILED/PARSING 可解析）
     * 副作用：必要时插入 WAITING 任务并投递到内部单线程执行器；终态任务在重试次数内被重置为 WAITING
     */
    KbIngestionTask submitParse(Long documentId);

    /**
     * 同步执行解析 + 分块 + 落库（测试、重试、后台任务调用）
     *
     * @param documentId 文档 id，不存在则记日志跳过
     * 副作用：原子抢占任务（claimWaiting）后执行，成功置 SUCCESS 并把文档推到 CHUNKED；
     * 失败置 FAILED、retry_count+1、文档置 FAILED；抢占失败直接返回（任务已归他人）
     */
    void parseAndChunk(Long documentId);

    /**
     * 后台恢复已抢占的任务（由恢复调度器调用，复用现有执行器）
     *
     * @param taskId 任务 id
     * @param workerId 恢复时新生成的执行者标识，必须与库中 worker_id 一致才继续
     * 副作用：任务须已是 PROCESSING，否则直接忽略；实际执行在异步线程中完成
     */
    void submitRecoveredTask(Long taskId, String workerId);

    /**
     * 分块预览：按 chunk_index 升序
     *
     * @param documentId 文档 id
     * @return 该文档全部分块（含 DELETED，供审核界面展示）
     * @throws ResponseStatusException 404 文档不存在
     */
    List<com.example.campusrepair.entity.KbDocumentChunk> listChunks(Long documentId);
}
