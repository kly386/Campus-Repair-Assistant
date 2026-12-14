package com.example.campusrepair.dto;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 故障类别视图（管理端列表/详情返回）。
 */
@Data
public class CategoryView {

    private Long id;
    private String name;
    private String code;
    private String description;
    private Long parentId;
    private Integer isSelfFix;
    private LocalDateTime gmtCreate;
    private LocalDateTime gmtModified;
}
