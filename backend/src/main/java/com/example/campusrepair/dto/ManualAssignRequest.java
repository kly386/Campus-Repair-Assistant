package com.example.campusrepair.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 人工干预派单请求体。
 *
 * <p>自动派单无候选或现场需要临时调整时，由管理员指定师傅；
 * workerId 必填，reason 用于派单审计留痕。</p>
 *
 * @Author 开璐瑶
 */
@Data
public class ManualAssignRequest {

    @NotNull(message = "请选择要指派的师傅")
    private Long workerId;

    @Size(max = 200, message = "指派原因不能超过 200 个字符")
    private String reason;
}
