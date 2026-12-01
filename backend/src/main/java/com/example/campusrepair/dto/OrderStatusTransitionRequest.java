package com.example.campusrepair.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

/** 工单状态流转请求。 */
@Data
public class OrderStatusTransitionRequest {

    @NotBlank(message = "目标状态不能为空")
    private String targetStatus;

    @NotBlank(message = "幂等键不能为空")
    @Size(max = 64, message = "幂等键不能超过64个字符")
    private String idempotencyKey;

    @NotNull(message = "工单版本号不能为空")
    private Integer expectedVersion;

    @Size(max = 500, message = "维修结论不能超过500个字符")
    private String result;

    @Size(max = 200, message = "备注不能超过200个字符")
    private String remark;
}