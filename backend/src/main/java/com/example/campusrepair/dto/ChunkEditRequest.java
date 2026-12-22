package com.example.campusrepair.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 管理员编辑分块内容。
 *
 * <p>对应 PUT /api/knowledge/documents/{id}/chunks/{chunkId} 的请求体；
 * content 为必填（@NotBlank，服务层再判空白并 strip），保存后分块回到待审核状态。
 */
@Data
public class ChunkEditRequest {

    @NotBlank(message = "分块内容不能为空")
    private String content;
}
