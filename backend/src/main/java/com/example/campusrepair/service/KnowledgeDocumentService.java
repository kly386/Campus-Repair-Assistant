package com.example.campusrepair.service;

import com.example.campusrepair.entity.KbDocument;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

/**
 * 知识库文档上传与管理（V1 文档解析链路）。
 *
 * <p>MySQL 保存文档权威记录，原始文件存 MinIO；解析/分块/索引由后续阶段异步完成。
 *
 * <p>位于入库管道第 1 步（上传）：upload 校验并写 MinIO、建 kb_document（UPLOADED）
 * 与初始 WAITING 的 kb_ingestion_task，后续解析/分块/审核/索引由下游服务异步推进。
 * 输入为 MultipartFile 与分类 id，输出为 kb_document 实体；校验或存储失败直接抛
 * ResponseStatusException 给调用方，本阶段不涉及任务重试。
 */
public interface KnowledgeDocumentService {

    /**
     * 上传文档：校验格式/大小、SHA-256 去重、存 MinIO、建入库任务
     *
     * @param userId 上传用户（需已登录），为 null 抛 401
     * @param file 原始文件，仅限 pdf/docx/txt 且不超过 50MB
     * @param categoryId 可选分类 id
     * @return 保存后的 kb_document：状态 UPLOADED、version=1、current_version_flag=false
     * @throws ResponseStatusException 400 校验失败；409 相同 SHA-256 文件已存在（FAILED/REJECTED 血缘除外）；
     *                                 503 MinIO 未配置；500 写 MinIO 失败
     * 副作用：写 MinIO、插入 kb_document、创建 WAITING/PARSE 的 kb_ingestion_task（幂等键 parse:文档:版本）
     */
    KbDocument upload(Long userId, MultipartFile file, Long categoryId);

    /**
     * 文档详情
     *
     * @param id 文档 id
     * @return kb_document 记录
     * @throws ResponseStatusException 404 文档不存在
     */
    KbDocument get(Long id);

    /**
     * 文档列表，可按状态/类别过滤
     *
     * @param status 可空；空白表示不过滤，非空按大写后精确匹配 document_status
     * @param categoryId 可空；非空按分类过滤
     * @return 按 id 倒序的文档列表（纯内存过滤，不参与 SQL 分页）
     */
    List<KbDocument> list(String status, Long categoryId);

    /**
     * 停用文档：状态置 OFFLINE，关联分块置 INACTIVE（检索不可见）
     *
     * @param id 文档 id
     * @throws ResponseStatusException 404 文档不存在
     * 副作用：行锁更新 kb_document、批量改分块状态，并投递 kb_vector_cleanup_task
     * （立即用 MySQL 状态阻断检索，Chroma 删除交给可重试清理任务）；重复停用幂等返回
     */
    void offline(Long id);

    /**
     * 重新启用文档：校验可发布分块并进入索引流程
     *
     * @param id 文档 id，必须处于 OFFLINE
     * @return 更新后的 kb_document（状态 INDEXING）
     * @throws ResponseStatusException 404 文档不存在；409 存在更新的已发布版本、
     *         仍有解析/索引任务、向量清理未完成、或没有 APPROVED 分块
     * 副作用：APPROVED 分块置 ACTIVE 且向量/BM25 索引状态重置 PENDING（等待索引阶段重建）
     */
    KbDocument enable(Long id);

    /**
     * 永久删除已停用文档及其原始文件、分块与派生向量
     *
     * @param id 文档 id，必须处于 OFFLINE
     * @throws ResponseStatusException 409 文档未停用或仍有 WAITING/PROCESSING 任务；
     *         503 MinIO 未配置、向量清理或原始文件删除失败（失败时保留记录可重试）
     * 副作用：先清 Chroma 派生向量与 MinIO 原始文件，再级联删分块、入库任务、清理任务与文档记录
     */
    void delete(Long id);
}
