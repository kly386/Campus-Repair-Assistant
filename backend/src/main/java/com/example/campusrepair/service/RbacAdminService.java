package com.example.campusrepair.service;

import com.example.campusrepair.dto.PermissionUpsertRequest;
import com.example.campusrepair.dto.RoleUpsertRequest;
import com.example.campusrepair.entity.Permission;
import com.example.campusrepair.entity.Role;
import com.example.campusrepair.entity.RolePermission;
import com.example.campusrepair.entity.User;
import com.example.campusrepair.entity.UserRole;
import com.example.campusrepair.exception.AuthException;
import com.example.campusrepair.repository.PermissionRepository;
import com.example.campusrepair.repository.RolePermissionRepository;
import com.example.campusrepair.repository.RoleRepository;
import com.example.campusrepair.repository.UserRepository;
import com.example.campusrepair.repository.UserRoleRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * RBAC 管理服务。
 *
 * <p>提供角色/权限的增删改查与关联配置；角色编码、权限编码创建后不可修改。
 * 角色或权限变更后立即吊销受影响用户的全部 Token，用户重新登录即可拿到新权限；
 * 即使旧 Token 尚未过期也无法继续访问，满足禅道式“权限实时校验 + 会话绑定”。</p>
 */
@Service
@RequiredArgsConstructor
public class RbacAdminService {

    private static final Set<String> PERMISSION_TYPES = Set.of("MENU", "API", "BUTTON");
    private static final String BUILTIN_ADMIN_ROLE = "ADMIN";//禁止删除内置admin
    private static final String SUPER_PERMISSION = "*:*";//禁止删除超级权限
    private static final String DEFAULT_LEGACY_ROLE = "STUDENT";//没有有效权限的，兼容字段设为student
    //`Repository`：读写数据库
    private final RoleRepository roleRepository;
    private final PermissionRepository permissionRepository;
    private final UserRepository userRepository;
    private final UserRoleRepository userRoleRepository;
    private final RolePermissionRepository rolePermissionRepository;
    private final TokenSessionService tokenSessionService;
    private final AuthAuditService auditService;

    // ======================== 查询 ========================

    @Transactional(readOnly = true)
    public List<Role> roles() {
        return roleRepository.findByIsDeletedOrderByIdAsc(0);
    }

    @Transactional(readOnly = true)
    public List<Permission> permissions() {
        return permissionRepository.findByIsDeletedOrderBySortNoAscIdAsc(0);
    }

    // ======================== 角色 CRUD ========================

    /** 新增角色；编码已存在且已软删除时恢复并更新名称/说明。 */
    @Transactional
    public Role createRole(RoleUpsertRequest req, Long operatorId, String ip) {
        String code = normalizeRoleCode(req.getCode());//规范化编码
        String name = req.getName().trim();
        String description = trimToNull(req.getDescription());
        Role existing = roleRepository.findByCode(code).orElse(null);
        if (existing != null) {
            if (Integer.valueOf(0).equals(existing.getIsDeleted())) {
                throw AuthException.badRequest("角色编码已存在：" + code);
            }
            //查到删除的是软删除角色
            existing.setIsDeleted(0);
            existing.setName(name);
            existing.setDescription(description);
            Role saved = roleRepository.save(existing);
            auditService.audit("ROLE_RESTORED", operatorId, null, saved.getId(),
                    "恢复并更新角色 " + code, ip);
            return saved;
        }
        //完全不存在 创建新的role
        Role role = new Role();
        role.setCode(code);
        role.setName(name);
        role.setDescription(description);
        role.setIsDeleted(0);
        Role saved = roleRepository.save(role);
        auditService.audit("ROLE_CREATED", operatorId, null, saved.getId(),
                "创建角色 " + code, ip);
        return saved;
    }

    /** 修改角色名称和说明；角色编码不可变更。 */
    @Transactional
    public Role updateRole(Long roleId, RoleUpsertRequest req, Long operatorId, String ip) {
        Role role = activeRole(roleId);
        String code = normalizeRoleCode(req.getCode());
        if (!role.getCode().equals(code)) {
            throw AuthException.badRequest("角色编码创建后不可修改");
        }
        role.setName(req.getName().trim());
        role.setDescription(trimToNull(req.getDescription()));
        Role saved = roleRepository.save(role);
        auditService.audit("ROLE_UPDATED", operatorId, null, roleId,
                "更新角色 " + code + " 名称/说明", ip);
        return saved;
    }

    /** 软删除角色：移除角色权限与用户关联，吊销受影响用户会话并同步兼容角色字段。 */
    @Transactional
    public void deleteRole(Long roleId, Long operatorId, String ip) {
        Role role = activeRole(roleId);
        if (BUILTIN_ADMIN_ROLE.equalsIgnoreCase(role.getCode())) {
            throw AuthException.badRequest("内置管理员角色不允许删除");
        }
        List<Long> affectedUserIds = userRoleRepository.findByRoleId(roleId).stream()
                .map(UserRole::getUserId)
                .distinct()
                .toList();
        rolePermissionRepository.deleteByRoleId(roleId);//删除该角色与权限的关联
        userRoleRepository.deleteByRoleId(roleId);//删除用户与该角色的关联
        role.setIsDeleted(1);
        roleRepository.save(role);
        int revoked = syncLegacyRoleAndRevoke(affectedUserIds, "ROLE_DELETED");
        auditService.audit("ROLE_DELETED", operatorId, null, roleId,
                "删除角色 " + role.getCode() + "，吊销会话 " + revoked + " 个", ip);
    }

    // ======================== 权限 CRUD ========================

    /** 新增权限；编码已存在且已软删除时恢复并更新。 */
    @Transactional
    public Permission createPermission(PermissionUpsertRequest req, Long operatorId, String ip) {
        String code = normalizePermissionCode(req.getCode());
        String type = normalizePermissionType(req.getType());//规范化type（只能是menu,api,button）
        Permission existing = permissionRepository.findByCode(code).orElse(null);
        if (existing != null) {
            if (Integer.valueOf(0).equals(existing.getIsDeleted())) {
                throw AuthException.badRequest("权限编码已存在：" + code);
            }
            applyPermissionFields(existing, req, type, existing.getId());
            existing.setIsDeleted(0);
            Permission saved = permissionRepository.save(existing);
            auditService.audit("PERMISSION_RESTORED", operatorId, null, saved.getId(),
                    "恢复并更新权限 " + code, ip);
            return saved;
        }
        Permission permission = new Permission();
        permission.setCode(code);
        applyPermissionFields(permission, req, type, null);
        permission.setIsDeleted(0);
        Permission saved = permissionRepository.save(permission);
        auditService.audit("PERMISSION_CREATED", operatorId, null, saved.getId(),
                "创建权限 " + code, ip);
        return saved;
    }

    /** 修改权限元数据；权限编码不可变更，权限每次请求实时加载因此无需吊销会话。 */
    @Transactional
    public Permission updatePermission(Long permissionId, PermissionUpsertRequest req,
                                       Long operatorId, String ip) {
        Permission permission = activePermission(permissionId);
        String code = normalizePermissionCode(req.getCode());
        if (!permission.getCode().equals(code)) {
            throw AuthException.badRequest("权限编码创建后不可修改");
        }
        String type = normalizePermissionType(req.getType());
        if ("MENU".equalsIgnoreCase(permission.getType()) && !"MENU".equals(type)
                && permissionRepository.existsByParentIdAndIsDeleted(permissionId, 0)) {
            throw AuthException.badRequest("存在子菜单，不能修改为非 MENU 类型");
        }
        applyPermissionFields(permission, req, type, permissionId);
        Permission saved = permissionRepository.save(permission);
        auditService.audit("PERMISSION_UPDATED", operatorId, null, permissionId,
                "更新权限 " + code + " 元数据", ip);
        return saved;
    }

    /** 软删除权限：移除角色关联，吊销持有该权限角色的用户会话。 */
    @Transactional
    public void deletePermission(Long permissionId, Long operatorId, String ip) {
        Permission permission = activePermission(permissionId);
        if (SUPER_PERMISSION.equals(permission.getCode())) {
            throw AuthException.badRequest("超级权限 *:* 不允许删除");
        }
        if (permissionRepository.existsByParentIdAndIsDeleted(permissionId, 0)) {
            throw AuthException.badRequest("存在子权限，请先删除子权限");
        }
        List<Long> affectedRoleIds = rolePermissionRepository.findByPermissionId(permissionId).stream()
                .map(RolePermission::getRoleId)
                .distinct()
                .toList();
        Set<Long> affectedUserIds = new HashSet<>();
        for (Long roleId : affectedRoleIds) {
            userRoleRepository.findByRoleId(roleId).stream()
                    .map(UserRole::getUserId)
                    .forEach(affectedUserIds::add);
        }
        rolePermissionRepository.deleteByPermissionId(permissionId);
        permission.setIsDeleted(1);
        permissionRepository.save(permission);
        int revoked = 0;
        for (Long userId : affectedUserIds) {
            revoked += tokenSessionService.revokeAll(userId, "PERMISSION_DELETED");
        }
        auditService.audit("PERMISSION_DELETED", operatorId, null, permissionId,
                "删除权限 " + permission.getCode() + "，吊销会话 " + revoked + " 个", ip);
    }

    // ======================== 关联配置 ========================

    /** 替换用户角色集合，并吊销用户全部会话。
     * 给用户分配角色*/
    @Transactional
    public void assignUserRoles(Long targetUserId, Set<Long> roleIds, Long operatorId, String ip) {
        User user = userRepository.findByIdAndIsDeleted(targetUserId, 0)
                .orElseThrow(() -> AuthException.badRequest("用户不存在"));
        Set<Long> normalized = roleIds == null ? Set.of() : new HashSet<>(roleIds);
        List<Role> roles = roleRepository.findAllById(normalized).stream()
                .sorted(Comparator.comparing(Role::getId))
                .toList();
        if (roles.size() != normalized.size()
                || roles.stream().anyMatch(r -> !Integer.valueOf(0).equals(r.getIsDeleted()))) {
            throw AuthException.badRequest("包含无效角色");
        }
        userRoleRepository.deleteByUserId(targetUserId);
        for (Role role : roles) {
            UserRole userRole = new UserRole();
            userRole.setUserId(targetUserId);
            userRole.setRoleId(role.getId());
            userRoleRepository.save(userRole);
        }
        user.setRole(roles.isEmpty() ? DEFAULT_LEGACY_ROLE : roles.get(0).getCode());
        userRepository.save(user);
        int revoked = tokenSessionService.revokeAll(targetUserId, "ROLE_CHANGED");
        auditService.audit("USER_ROLE_CHANGED", operatorId, targetUserId, null,
                "用户角色更新为 " + normalized + "，吊销会话 " + revoked + " 个", ip);
    }

    /** 替换角色权限集合，并吊销该角色下全部用户的会话。 */
    @Transactional
    public void assignRolePermissions(Long roleId, Set<Long> permissionIds, Long operatorId, String ip) {
        Role role = activeRole(roleId);
        Set<Long> normalized = permissionIds == null ? Set.of() : new HashSet<>(permissionIds);
        List<Permission> permissions = permissionRepository.findAllById(normalized);
        if (permissions.size() != normalized.size()
                || permissions.stream().anyMatch(p -> !Integer.valueOf(0).equals(p.getIsDeleted()))) {
            throw AuthException.badRequest("包含无效权限");
        }

        rolePermissionRepository.deleteByRoleId(roleId);
        for (Permission permission : permissions) {
            RolePermission relation = new RolePermission();
            relation.setRoleId(roleId);
            relation.setPermissionId(permission.getId());
            rolePermissionRepository.save(relation);
        }
        List<Long> userIds = userRoleRepository.findByRoleId(roleId).stream()
                .map(UserRole::getUserId)
                .distinct()
                .toList();
        int revokedTotal = 0;
        for (Long userId : userIds) {
            revokedTotal += tokenSessionService.revokeAll(userId, "PERMISSION_CHANGED");
        }
        auditService.audit("ROLE_PERMISSION_CHANGED", operatorId, null, roleId,
                "角色 " + role.getCode() + " 权限更新为 " + normalized
                        + "，吊销会话 " + revokedTotal + " 个", ip);
    }

    // ======================== 内部辅助 ========================
    //内部使用的 找一个正常角色
    private Role activeRole(Long roleId) {
        return roleRepository.findById(roleId)
                .filter(r -> Integer.valueOf(0).equals(r.getIsDeleted()))
                .orElseThrow(() -> AuthException.badRequest("角色不存在"));
    }

    private Permission activePermission(Long permissionId) {
        return permissionRepository.findById(permissionId)
                .filter(p -> Integer.valueOf(0).equals(p.getIsDeleted()))
                .orElseThrow(() -> AuthException.badRequest("权限不存在"));
    }

    private void applyPermissionFields(Permission permission, PermissionUpsertRequest req,
                                       String type, Long currentId) {
        validateParent(req.getParentId(), type, currentId);
        permission.setName(req.getName().trim());
        permission.setType(type);
        permission.setParentId(req.getParentId());
        permission.setRoutePath(trimToNull(req.getRoutePath()));
        permission.setComponent(trimToNull(req.getComponent()));
        permission.setApiPath(trimToNull(req.getApiPath()));
        permission.setHttpMethod(trimToNull(req.getHttpMethod()));
        permission.setIcon(trimToNull(req.getIcon()));
        permission.setSortNo(req.getSortNo() == null ? 0 : req.getSortNo());
    }
   //防止权限父子关系绕圈
    private void validateParent(Long parentId, String type, Long currentId) {
        if (parentId == null) {
            return;
        }
        Set<Long> visited = new HashSet<>();
        Long cursor = parentId;
        while (cursor != null) {
            if (cursor.equals(currentId)) {
                throw AuthException.badRequest("父权限不能是自身或其子权限");
            }
            if (!visited.add(cursor)) {
                throw AuthException.badRequest("权限父子关系存在循环");
            }
            Permission parent = permissionRepository.findById(cursor)
                    .filter(p -> Integer.valueOf(0).equals(p.getIsDeleted()))
                    .orElseThrow(() -> AuthException.badRequest("父权限不存在"));
            if ("MENU".equals(type) && !"MENU".equalsIgnoreCase(parent.getType())) {
                throw AuthException.badRequest("菜单的父权限必须是 MENU 类型");
            }
            cursor = parent.getParentId();
        }
    }
    //删除角色后的收尾
    private int syncLegacyRoleAndRevoke(List<Long> userIds, String reason) {
        int revoked = 0;
        for (Long userId : userIds) {
            userRepository.findByIdAndIsDeleted(userId, 0).ifPresent(user -> {
                List<Long> remainingRoleIds = userRoleRepository.findByUserId(userId).stream()
                        .map(UserRole::getRoleId)
                        .distinct()
                        .toList();
                String primary = roleRepository.findAllById(remainingRoleIds).stream()
                        .filter(role -> Integer.valueOf(0).equals(role.getIsDeleted()))
                        .sorted(Comparator.comparing(Role::getId))
                        .map(Role::getCode)
                        .findFirst()
                        .orElse(DEFAULT_LEGACY_ROLE);
                user.setRole(primary);
                userRepository.save(user);
            });
            revoked += tokenSessionService.revokeAll(userId, reason);
        }
        return revoked;
    }
    //规范角色编码
    private String normalizeRoleCode(String code) {
        return code == null ? "" : code.trim().toUpperCase();
    }
    //规范权限编码
    private String normalizePermissionCode(String code) {
        return code == null ? "" : code.trim();
    }
    //规范权限类型
    private String normalizePermissionType(String type) {
        String normalized = type == null ? "" : type.trim().toUpperCase();
        if (!PERMISSION_TYPES.contains(normalized)) {
            throw AuthException.badRequest("权限类型只能是 MENU / API / BUTTON");
        }
        return normalized;
    }
     //空白转null
    private String trimToNull(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        return value.trim();
    }
}
