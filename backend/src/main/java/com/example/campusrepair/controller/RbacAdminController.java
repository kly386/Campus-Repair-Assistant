package com.example.campusrepair.controller;

import com.example.campusrepair.config.AuthContext;
import com.example.campusrepair.dto.ApiResponse;
import com.example.campusrepair.dto.PermissionUpsertRequest;
import com.example.campusrepair.dto.RoleUpsertRequest;
import com.example.campusrepair.entity.Permission;
import com.example.campusrepair.entity.Role;
import com.example.campusrepair.security.RequirePermission;
import com.example.campusrepair.service.AccountLockService;
import com.example.campusrepair.service.RbacAdminService;
import com.example.campusrepair.util.RequestUtils;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Set;

/**
 * RBAC 与账号锁定管理接口。
 *- 接收前端发来的 HTTP 请求
 * - 看 URL、请求体里是什么
 * - 检查当前人有没有对应权限
 * - 取出当前操作人、客户端 IP
 * - 调用 `RbacAdminService` / `AccountLockService` 真正干活
 * - 把结果包装成 `ApiResponse` 返回
 * <p>角色/权限变更和锁定操作均写审计日志，并立即使目标用户 Token 失效。
 * 所有接口都带 {@link RequirePermission}，不能只靠前端隐藏菜单。</p>
 */
@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
public class RbacAdminController {

    private final RbacAdminService rbacAdminService;
    private final AccountLockService accountLockService;
    //查
    @GetMapping("/roles")
    @RequirePermission("system:role:read")
    public ApiResponse<List<Role>> roles() {
        return ApiResponse.success(rbacAdminService.roles());
    }
    //新增
    @PostMapping("/roles")
    @RequirePermission("system:role:create")
    public ApiResponse<Role> createRole(@Valid @RequestBody RoleUpsertRequest req,
                                       HttpServletRequest request) {
        Role role = rbacAdminService.createRole(req, AuthContext.userId(),
                RequestUtils.clientIp(request));
        return ApiResponse.success("角色已创建", role);
    }
    //修改
    @PutMapping("/roles/{roleId}")
    @RequirePermission("system:role:update")
    public ApiResponse<Role> updateRole(@PathVariable Long roleId,
                                        @Valid @RequestBody RoleUpsertRequest req,
                                        HttpServletRequest request) {
        Role role = rbacAdminService.updateRole(roleId, req, AuthContext.userId(),
                RequestUtils.clientIp(request));
        return ApiResponse.success("角色已更新", role);
    }
    //删除
    @DeleteMapping("/roles/{roleId}")
    @RequirePermission("system:role:delete")
    public ApiResponse<Void> deleteRole(@PathVariable Long roleId, HttpServletRequest request) {
        rbacAdminService.deleteRole(roleId, AuthContext.userId(), RequestUtils.clientIp(request));
        return ApiResponse.success("角色已删除，受影响用户需重新登录", null);
    }

    @GetMapping("/permissions")
    @RequirePermission("system:permission:read")
    public ApiResponse<List<Permission>> permissions() {
        return ApiResponse.success(rbacAdminService.permissions());
    }

    @PostMapping("/permissions")
    @RequirePermission("system:permission:create")
    public ApiResponse<Permission> createPermission(@Valid @RequestBody PermissionUpsertRequest req,
                                                    HttpServletRequest request) {
        Permission permission = rbacAdminService.createPermission(req, AuthContext.userId(),
                RequestUtils.clientIp(request));
        return ApiResponse.success("权限已创建", permission);
    }

    @PutMapping("/permissions/{permissionId}")
    @RequirePermission("system:permission:update")
    public ApiResponse<Permission> updatePermission(@PathVariable Long permissionId,
                                                    @Valid @RequestBody PermissionUpsertRequest req,
                                                    HttpServletRequest request) {
        Permission permission = rbacAdminService.updatePermission(permissionId, req,
                AuthContext.userId(), RequestUtils.clientIp(request));
        return ApiResponse.success("权限已更新", permission);
    }

    @DeleteMapping("/permissions/{permissionId}")
    @RequirePermission("system:permission:delete")
    public ApiResponse<Void> deletePermission(@PathVariable Long permissionId,
                                              HttpServletRequest request) {
        rbacAdminService.deletePermission(permissionId, AuthContext.userId(),
                RequestUtils.clientIp(request));
        return ApiResponse.success("权限已删除，受影响用户需重新登录", null);
    }
    //给用户分配角色
    @PutMapping("/users/{userId}/roles")
    @RequirePermission("system:user:role")
    public ApiResponse<Void> assignRoles(@PathVariable Long userId,
                                         @Valid @RequestBody UserRoleRequest req,
                                         HttpServletRequest request) {
        rbacAdminService.assignUserRoles(userId, req.getRoleIds(), AuthContext.userId(),
                RequestUtils.clientIp(request));
        return ApiResponse.success("角色已更新，目标用户需重新登录", null);
    }
    //给角色配置权限
    @PutMapping("/roles/{roleId}/permissions")
    @RequirePermission("system:role:permission")
    public ApiResponse<Void> assignPermissions(@PathVariable Long roleId,
                                               @Valid @RequestBody RolePermissionRequest req,
                                               HttpServletRequest request) {
        rbacAdminService.assignRolePermissions(roleId, req.getPermissionIds(), AuthContext.userId(),
                RequestUtils.clientIp(request));
        return ApiResponse.success("权限已更新，受影响用户需重新登录", null);
    }
    //锁定
    @PostMapping("/users/{userId}/lock")
    @RequirePermission("system:user:lock")
    public ApiResponse<Void> lock(@PathVariable Long userId,
                                  @Valid @RequestBody LockRequest req,
                                  HttpServletRequest request) {
        accountLockService.lockUser(userId, req.getMinutes(), AuthContext.userId(),
                RequestUtils.clientIp(request));
        return ApiResponse.success("账号已锁定", null);
    }

    @PostMapping("/users/{userId}/unlock")
    @RequirePermission("system:user:unlock")
    public ApiResponse<Void> unlock(@PathVariable Long userId, HttpServletRequest request) {
        accountLockService.unlockUser(userId, AuthContext.userId(), RequestUtils.clientIp(request));
        return ApiResponse.success("账号已解锁", null);
    }
    //内部静态类
    @Data
    public static class UserRoleRequest {
        private Set<Long> roleIds;
    }

    @Data
    public static class RolePermissionRequest {
        private Set<Long> permissionIds;
    }

    @Data
    public static class LockRequest {
        @Min(value = 1, message = "锁定时间至少 1 分钟")
        @Max(value = 1440, message = "锁定时间最多 1440 分钟")
        private long minutes = 10;
    }
}