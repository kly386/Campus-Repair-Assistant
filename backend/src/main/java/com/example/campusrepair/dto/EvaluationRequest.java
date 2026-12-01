package com.example.campusrepair.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

/** 学生提交服务评价的请求体。 */
@Data
public class EvaluationRequest {

    @NotNull(message = "工单ID不能为空")
    private Long orderId;

    @NotNull(message = "评分不能为空")
    @Min(value = 1, message = "评分最低为 1 星")
    @Max(value = 5, message = "评分最高为 5 星")
    private Integer score;

    @Size(max = 500, message = "评价内容不能超过 500 个字符")
    private String comment;
}
