package com.example.campusrepair.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 权限新增/修改请求。
 *
 * <p>权限编码创建后不可修改，因为后端 {@code @RequirePermission} 直接引用该编码；
 * 修改时只更新名称、类型、菜单/接口元数据。</p>
 */
@Data
public class PermissionUpsertRequest {

    @NotBlank(message = "权限编码不能为空")
    @Pattern(regexp = "^[A-Za-z0-9_*]+(:[A-Za-z0-9_*]+)+$",
            message = "权限编码格式应为 resource:action，例如 order:create")
    @Size(max = 100, message = "权限编码最多 100 个字符")
    private String code;

    @NotBlank(message = "权限名称不能为空")
    @Size(max = 50, message = "权限名称最多 50 个字符")
    private String name;

    @NotBlank(message = "权限类型不能为空")
    @Pattern(regexp = "^(MENU|API|BUTTON)$", message = "权限类型只能是 MENU / API / BUTTON")
    private String type;

    private Long parentId;

    @Size(max = 200, message = "路由路径最多 200 个字符")
    private String routePath;

    @Size(max = 200, message = "组件名最多 200 个字符")
    private String component;

    @Size(max = 200, message = "接口路径最多 200 个字符")
    private String apiPath;

    @Size(max = 10, message = "HTTP 方法最多 10 个字符")
    private String httpMethod;

    @Size(max = 50, message = "图标最多 50 个字符")
    private String icon;

    private Integer sortNo;
}
