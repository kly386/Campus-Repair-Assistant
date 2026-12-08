package com.example.campusrepair.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 故障类别新增/修改请求体。
 */
@Data
public class CategoryRequest {

    @NotBlank(message = "请填写类别名称")
    @Size(max = 50, message = "类别名称不能超过 50 个字符")
    private String name;

    @Size(max = 30, message = "类别编码不能超过 30 个字符")
    private String code;

    @Size(max = 200, message = "描述不能超过 200 个字符")
    private String description;

    /** 是否可自助解决: 1是/0否，空值按 0 处理 */
    private Integer isSelfFix;
}
