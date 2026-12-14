package com.example.campusrepair.dto;

import lombok.Data;

/**
 * 管理端检索测试请求
 */
@Data
public class RetrievalTestRequest {
    private String question;
    private Long categoryId;
    private Integer topK;
}
