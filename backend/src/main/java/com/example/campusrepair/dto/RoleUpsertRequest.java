package com.example.campusrepair.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 角色新增/修改请求。
 *
 * <p>角色编码创建后不可修改，避免已授权的接口权限标识失效；修改时只更新名称和说明。</p>
 */
@Data
public class RoleUpsertRequest {

    @NotBlank(message = "角色编码不能为空")
    @Pattern(regexp = "^[A-Za-z][A-Za-z0-9_]{1,49}$",
            message = "角色编码需以字母开头，仅允许字母、数字和下划线，长度 2-50")
    private String code;

    @NotBlank(message = "角色名称不能为空")
    @Size(max = 50, message = "角色名称最多 50 个字符")
    private String name;

    @Size(max = 200, message = "角色说明最多 200 个字符")
    private String description;
}
