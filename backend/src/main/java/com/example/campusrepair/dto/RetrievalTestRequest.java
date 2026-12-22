package com.example.campusrepair.dto;

import lombok.Data;

/**
 * 管理端检索测试请求
 *
 * <p>供“检索测试”接口入参：KnowledgeRetrievalService#test 据此跑一遍完整检索链路。
 * topK 缺省按 5 处理，并在服务端钳制到 1~20；categoryId 仅在非混合模式下作为分类过滤生效，
 * 混合模式（hybrid-enabled=true）与生产链路一致，不做分类过滤。
 */
@Data
public class RetrievalTestRequest {
    /** 查询句（问题/关键词）；空串时仍会执行检索，但一般得到空结果 */
    private String question;

    /** 可选分类 ID：仅旧链路（非混合检索）用于缩小候选范围 */
    private Long categoryId;

    /** 可选返回条数：缺省 5，服务端钳制到 [1, 20] */
    private Integer topK;
}
