package com.example.campusrepair.event;

/**
 * 知识条目变更事件
 *
 * @Description 新增/编辑/审核流转/回滚/软删除后由服务层发布，
 *              事务提交成功后再触发向量索引重建，避免新增写入入口漏刷缓存。
 * @Author 闵娟
 * @Date 2026-12-01
 * @Version 1.0
 */
public record KnowledgeChangedEvent(Long knowledgeId, String action) {
}
