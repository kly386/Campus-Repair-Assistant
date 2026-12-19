package com.example.campusrepair.service;

import com.example.campusrepair.entity.KbDocument;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

/**
 * 知识库文档上传与管理（V1 文档解析链路）。
 *
 * <p>MySQL 保存文档权威记录，原始文件存 MinIO；解析/分块/索引由后续阶段异步完成。
 */
public interface KnowledgeDocumentService {

    /** 上传文档：校验格式/大小、SHA-256 去重、存 MinIO、建入库任务 */
    KbDocument upload(Long userId, MultipartFile file, Long categoryId);

    /** 文档详情 */
    KbDocument get(Long id);

    /** 文档列表，可按状态/类别过滤 */
    List<KbDocument> list(String status, Long categoryId);

    /** 停用文档：状态置 OFFLINE，关联分块置 INACTIVE（检索不可见） */
    void offline(Long id);

    /** 重新启用文档：校验可发布分块并进入索引流程 */
    KbDocument enable(Long id);

    /** 永久删除已停用文档及其原始文件、分块与派生向量 */
    void delete(Long id);
}
