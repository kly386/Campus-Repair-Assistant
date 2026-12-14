package com.example.campusrepair.search.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 统一搜索文档：工单、知识库、压测数据都落到同一个结构。
 *
 * <p>工单与知识库放同一个索引，命中后前端用 docType 区分展示；
 * 1000 万压测数据放独立索引，避免把 semanticVector 这种大字段复制 1000 万份。</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
public class SearchDocument {

    /** 全局唯一文档 ID，格式：ORDER:123 / KNOWLEDGE:45 / BENCH:100。 */
    private String id;

    /** ORDER / KNOWLEDGE / BENCH。 */
    private String docType;

    /** 业务表主键，前端点击结果时用于跳转。 */
    private Long businessId;

    /** 压测索引递增序号（0 开始），深分页 search_after 的游标字段。 */
    private Long seq;

    private String title;
    private String content;
    private String keywords;
    private String category;
    private String status;
    private String building;
    private String room;
    private String orderNo;
    private Long ownerId;

    /** 展示用时间字符串，例如 2026-12-04 10:30:00。 */
    private String createdAt;
    private Long createdAtMillis;

    /** 自动补全字段，写 title / orderNo / keyword 等候选词。 */
    private List<String> suggest;

    /** 语义向量。dims 必须与 app.search.semantic.dims 一致。 */
    private List<Float> semanticVector;

    /** bge-m3 或 local-hash-v1，用于避免不同向量模型混搜。 */
    private String vectorModel;

    /** 软删除标记；搜索时统一过滤 deleted=false。 */
    private Boolean deleted;
}
