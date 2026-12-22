package com.example.campusrepair.service;

import com.example.campusrepair.dto.DiagnosisResult;
import com.example.campusrepair.dto.KnowledgeDetailDTO;
import com.example.campusrepair.dto.KnowledgeSaveRequest;
import com.example.campusrepair.entity.KnowledgeHistory;
import com.example.campusrepair.entity.KnowledgeBase;

import java.util.List;

/**
 * 知识库业务接口（knowledge_base 为唯一数据源）
 *
 * @Description 管理员端 CRUD/审核/回滚 + 学生端浏览/搜索/helpful + 自助诊断问答落库。
 *              向量检索由 KnowledgeVectorCache 负责，本接口只负责编排与落库。
 *              写操作在事务提交后发布 KnowledgeChangedEvent，由监听器异步重建索引，
 *              本接口不直接刷新缓存；编辑/回滚前写 knowledge_history 版本快照，步骤存 knowledge_step。
 * @Author 闵娟
 * @Date 2026-11-17
 * @Version 1.1
 */
public interface KnowledgeService {

    /* ---------- 管理员端（权限码 knowledge:manage） ---------- */

    /** 新增知识：初始审核态 PENDING、index_status=PENDING；副作用——替换步骤、发 CREATE 事件 */
    KnowledgeBase create(KnowledgeSaveRequest request);

    /** 编辑知识：先写 knowledge_history 当前快照（版本链只增不改），版本号 +1；副作用——替换步骤、发 UPDATE 事件 */
    KnowledgeBase update(Long id, KnowledgeSaveRequest request);

    /**
     * 审核状态流转（PENDING/APPROVED/REJECTED/OFFLINE 四态）。
     *
     * @param reviewStatus 目标状态，非法值抛 400
     * @return 更新后的条目；副作用——APPROVED 前做高风险校验并置 index_status=PENDING，发 REVIEW:<目标态> 事件
     */
    KnowledgeBase review(Long id, String reviewStatus);

    /**
     * 回滚到指定历史版本（knowledge_history 主键）。
     *
     * @return 回滚后的条目；副作用——回滚前先对当前内容再存一次快照、版本号 +1、发 ROLLBACK 事件
     */
    KnowledgeBase rollback(Long historyId);

    /** 软删除（is_deleted=true，数据保留）；副作用——发 DELETE 事件，重建后从索引剔除 */
    void delete(Long id);

    /** 管理端列表，按审核状态/分类过滤（空值不过滤）；只读走从库 */
    List<KnowledgeBase> adminList(String reviewStatus, Long categoryId);

    /** 管理端知识详情（含结构化字段与步骤），稳定 DTO 契约 */
    KnowledgeDetailDTO adminDetail(Long id);

    /** 条目版本快照列表，按 id 升序（时间正序）；只读走从库 */
    List<KnowledgeHistory> history(Long knowledgeId);

    /* ---------- 学生端（权限码 menu:diagnosis） ---------- */

    /** 学生端浏览：仅返回已上架且未删除条目，可按分类过滤；只读走从库 */
    List<KnowledgeBase> browse(Long categoryId);

    /** 学生端关键词搜索（MySQL LIKE）；空白关键词直接返回空列表 */
    List<KnowledgeBase> search(String keyword);

    /** helpful 计数 +1 并返回最新值；条目不存在或未上架时抛 404 */
    long helpful(Long id);

    /* ---------- 自助诊断（RAG 问答） ---------- */

    /** 学生提问：内存向量 Top3（异常降级 LIKE）→ 落 diagnosis_session */
    DiagnosisResult ask(Long userId, String question, String conversationId);

    /** 无附件默认实现直接转发；实现类覆盖为带附件重载以支持图片识别链路 */
    default DiagnosisResult ask(Long userId, String question, String conversationId, java.util.List<Long> attachmentIds) {
        return ask(userId, question, conversationId);
    }

    /** 学生反馈"是否解决"：is_solved 落库；解决时给命中条目 helpful +1 */
    void markSolved(Long sessionId, Long userId, boolean solved);
}
