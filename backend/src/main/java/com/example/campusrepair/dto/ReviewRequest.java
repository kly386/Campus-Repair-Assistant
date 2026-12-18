package com.example.campusrepair.dto;

import jakarta.validation.constraints.NotNull;
import lombok.Data;

/** 审核请求：true 通过，false 拒绝。 */
@Data
public class ReviewRequest {

    @NotNull(message = "审核结论不能为空")
    private Boolean approved;
}
