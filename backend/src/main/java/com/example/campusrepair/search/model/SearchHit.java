package com.example.campusrepair.search.model;

import lombok.Builder;
import lombok.Data;

import java.util.List;
import java.util.Map;

/** 单条搜索结果，highlight 字段已经转成可安全渲染的 HTML。 */
@Data
@Builder
public class SearchHit {

    private String id;
    private String docType;
    private Long businessId;
    /** 压测索引的递增序号。 */
    private Long seq;
    private String title;
    /** 标题高亮 HTML，已做 XSS 转义，只保留 <mark>。 */
    private String titleHtml;
    private String content;
    private String contentHtml;
    private String keywords;
    private String category;
    private String status;
    private String building;
    private String room;
    private String orderNo;
    private String createdAt;
    private double score;
    private Map<String, List<String>> highlights;
    private String route;
}
