package com.example.campusrepair.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/** 管理员编辑分块内容。 */
@Data
public class ChunkEditRequest {

    @NotBlank(message = "分块内容不能为空")
    private String content;
}
