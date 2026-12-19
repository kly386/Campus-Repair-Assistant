package com.example.campusrepair;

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
import com.example.campusrepair.service.AuthAuditService;
import com.example.campusrepair.service.RbacAdminService;
import com.example.campusrepair.service.TokenSessionService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RbacAdminServiceTest {

    @Mock
    private RoleRepository roleRepository;
    @Mock
    private PermissionRepository permissionRepository;
    @Mock
    private UserRepository userRepository;
    @Mock
    private UserRoleRepository userRoleRepository;
    @Mock
    private RolePermissionRepository rolePermissionRepository;
    @Mock
    private TokenSessionService tokenSessionService;
    @Mock
    private AuthAuditService auditService;

    @InjectMocks
    private RbacAdminService service;

    // ======================== 角色 ========================

    @Test
    void createRoleRejectsDuplicateActiveCode() {
        when(roleRepository.findByCode("AUDITOR")).thenReturn(Optional.of(role(5L, "AUDITOR", 0)));

        assertThrows(AuthException.class,
                () -> service.createRole(roleReq("auditor", "审计员", null), 9L, "127.0.0.1"));
        verify(roleRepository, never()).save(any());
    }

    @Test
    void createRoleRevivesDeletedRole() {
        Role deleted = role(5L, "AUDITOR", 1);
        when(roleRepository.findByCode("AUDITOR")).thenReturn(Optional.of(deleted));
        when(roleRepository.save(any(Role.class))).thenAnswer(inv -> inv.getArgument(0));

        Role saved = service.createRole(roleReq("auditor", "审计员", "恢复测试"), 9L, "127.0.0.1");

        assertEquals(0, saved.getIsDeleted());
        assertEquals("审计员", saved.getName());
        assertEquals("恢复测试", saved.getDescription());
        verify(auditService).audit(eq("ROLE_RESTORED"), eq(9L), any(), eq(5L), any(), eq("127.0.0.1"));
    }

    @Test
    void updateRoleRejectsCodeChange() {
        when(roleRepository.findById(3L)).thenReturn(Optional.of(role(3L, "WORKER", 0)));

        assertThrows(AuthException.class,
                () -> service.updateRole(3L, roleReq("OTHER", "新名称", null), 9L, "127.0.0.1"));
        verify(roleRepository, never()).save(any());
    }

    @Test
    void updateRoleChangesNameAndDescription() {
        Role worker = role(3L, "WORKER", 0);
        when(roleRepository.findById(3L)).thenReturn(Optional.of(worker));
        when(roleRepository.save(any(Role.class))).thenAnswer(inv -> inv.getArgument(0));

        Role saved = service.updateRole(3L, roleReq("worker", "维修师傅", "新说明"), 9L, "127.0.0.1");

        assertEquals("维修师傅", saved.getName());
        assertEquals("新说明", saved.getDescription());
        verify(auditService).audit(eq("ROLE_UPDATED"), eq(9L), any(), eq(3L), any(), eq("127.0.0.1"));
    }

    @Test
    void deleteRoleForbidsBuiltinAdmin() {
        when(roleRepository.findById(1L)).thenReturn(Optional.of(role(1L, "ADMIN", 0)));

        assertThrows(AuthException.class, () -> service.deleteRole(1L, 9L, "127.0.0.1"));
        verify(rolePermissionRepository, never()).deleteByRoleId(anyLong());
        verify(userRoleRepository, never()).deleteByRoleId(anyLong());
    }

    @Test
    void deleteRoleRemovesAssociationsRevokesSessionsAndSyncsLegacyRole() {
        Role worker = role(3L, "WORKER", 0);
        User onlyWorker = user(101L, "WORKER");
        User alsoAdmin = user(102L, "WORKER");
        when(roleRepository.findById(3L)).thenReturn(Optional.of(worker));
        when(userRoleRepository.findByRoleId(3L)).thenReturn(List.of(
                userRole(101L, 3L), userRole(101L, 3L), userRole(102L, 3L)));
        when(roleRepository.save(any(Role.class))).thenAnswer(inv -> inv.getArgument(0));
        when(userRepository.findByIdAndIsDeleted(101L, 0)).thenReturn(Optional.of(onlyWorker));
        when(userRepository.findByIdAndIsDeleted(102L, 0)).thenReturn(Optional.of(alsoAdmin));
        when(userRoleRepository.findByUserId(101L)).thenReturn(List.of());
        when(userRoleRepository.findByUserId(102L)).thenReturn(List.of(userRole(102L, 1L)));
        when(roleRepository.findAllById(List.of())).thenReturn(List.of());
        when(roleRepository.findAllById(List.of(1L))).thenReturn(List.of(role(1L, "ADMIN", 0)));
        when(tokenSessionService.revokeAll(101L, "ROLE_DELETED")).thenReturn(2);
        when(tokenSessionService.revokeAll(102L, "ROLE_DELETED")).thenReturn(1);

        service.deleteRole(3L, 9L, "127.0.0.1");

        assertEquals(1, worker.getIsDeleted());
        assertEquals("STUDENT", onlyWorker.getRole());
        assertEquals("ADMIN", alsoAdmin.getRole());
        verify(rolePermissionRepository).deleteByRoleId(3L);
        verify(userRoleRepository).deleteByRoleId(3L);
        verify(tokenSessionService).revokeAll(101L, "ROLE_DELETED");
        verify(tokenSessionService).revokeAll(102L, "ROLE_DELETED");
        verify(auditService).audit(eq("ROLE_DELETED"), eq(9L), any(), eq(3L), any(), eq("127.0.0.1"));
    }

    // ======================== 权限 ========================

    @Test
    void createPermissionNormalizesTypeAndRejectsDuplicateCode() {
        when(permissionRepository.findByCode("order:cancel")).thenReturn(Optional.of(permission(99L, "order:cancel", 0)));
        assertThrows(AuthException.class,
                () -> service.createPermission(permissionReq("order:cancel", "取消工单", "API"), 9L, "127.0.0.1"));

        when(permissionRepository.findByCode("order:refund")).thenReturn(Optional.empty());
        when(permissionRepository.save(any(Permission.class))).thenAnswer(inv -> inv.getArgument(0));
        Permission saved = service.createPermission(permissionReq(" order:refund ", "退款", "api"),
                9L, "127.0.0.1");
        assertEquals("order:refund", saved.getCode());
        assertEquals("API", saved.getType());
        assertEquals(0, saved.getIsDeleted());
    }

    @Test
    void updatePermissionRejectsNonMenuTypeWhenChildrenExist() {
        Permission menu = permission(6L, "menu:system", 0);
        menu.setType("MENU");
        when(permissionRepository.findById(6L)).thenReturn(Optional.of(menu));
        when(permissionRepository.existsByParentIdAndIsDeleted(6L, 0)).thenReturn(true);

        PermissionUpsertRequest req = permissionReq("menu:system", "系统管理", "API");
        assertThrows(AuthException.class,
                () -> service.updatePermission(6L, req, 9L, "127.0.0.1"));
        verify(permissionRepository, never()).save(any());
    }

    @Test
    void updatePermissionRejectsParentCycle() {
        Permission child = permission(7L, "menu:system:user", 0);
        child.setType("MENU");
        child.setParentId(6L);
        Permission parent = permission(6L, "menu:system", 0);
        parent.setType("MENU");
        parent.setParentId(7L);
        when(permissionRepository.findById(7L)).thenReturn(Optional.of(child));

        PermissionUpsertRequest req = permissionReq("menu:system:user", "用户管理", "MENU");
        req.setParentId(7L);
        assertThrows(AuthException.class,
                () -> service.updatePermission(7L, req, 9L, "127.0.0.1"));
    }

    @Test
    void deletePermissionForbidsSuperPermission() {
        when(permissionRepository.findById(40L)).thenReturn(Optional.of(permission(40L, "*:*", 0)));

        assertThrows(AuthException.class,
                () -> service.deletePermission(40L, 9L, "127.0.0.1"));
        verify(rolePermissionRepository, never()).deleteByPermissionId(anyLong());
    }

    @Test
    void deletePermissionRejectsWhenChildrenExist() {
        when(permissionRepository.findById(6L)).thenReturn(Optional.of(permission(6L, "menu:system", 0)));
        when(permissionRepository.existsByParentIdAndIsDeleted(6L, 0)).thenReturn(true);

        assertThrows(AuthException.class,
                () -> service.deletePermission(6L, 9L, "127.0.0.1"));
    }

    @Test
    void deletePermissionRevokesUsersHoldingAffectedRoles() {
        Permission perm = permission(33L, "system:user:role", 0);
        when(permissionRepository.findById(33L)).thenReturn(Optional.of(perm));
        when(permissionRepository.existsByParentIdAndIsDeleted(33L, 0)).thenReturn(false);
        when(rolePermissionRepository.findByPermissionId(33L)).thenReturn(List.of(
                rolePermission(1L, 33L), rolePermission(2L, 33L)));
        when(userRoleRepository.findByRoleId(1L)).thenReturn(List.of(userRole(9L, 1L)));
        when(userRoleRepository.findByRoleId(2L)).thenReturn(List.of(userRole(9L, 2L), userRole(10L, 2L)));
        when(tokenSessionService.revokeAll(9L, "PERMISSION_DELETED")).thenReturn(1);
        when(tokenSessionService.revokeAll(10L, "PERMISSION_DELETED")).thenReturn(1);
        when(permissionRepository.save(any(Permission.class))).thenAnswer(inv -> inv.getArgument(0));

        service.deletePermission(33L, 9L, "127.0.0.1");

        assertEquals(1, perm.getIsDeleted());
        verify(rolePermissionRepository).deleteByPermissionId(33L);
        verify(tokenSessionService).revokeAll(9L, "PERMISSION_DELETED");
        verify(tokenSessionService).revokeAll(10L, "PERMISSION_DELETED");
        verify(auditService).audit(eq("PERMISSION_DELETED"), eq(9L), any(), eq(33L), any(), eq("127.0.0.1"));
    }

    // ======================== 关联配置 ========================

    @Test
    void assignUserRolesClearsLegacyRoleWhenRoleSetEmpty() {
        User user = user(5L, "ADMIN");
        when(userRepository.findByIdAndIsDeleted(5L, 0)).thenReturn(Optional.of(user));
        when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
        when(tokenSessionService.revokeAll(5L, "ROLE_CHANGED")).thenReturn(3);

        service.assignUserRoles(5L, Set.of(), 9L, "127.0.0.1");

        assertEquals("STUDENT", user.getRole());
        verify(userRoleRepository).deleteByUserId(5L);
        verify(tokenSessionService).revokeAll(5L, "ROLE_CHANGED");
    }

    @Test
    void assignRolePermissionsRejectsUnknownPermission() {
        when(roleRepository.findById(2L)).thenReturn(Optional.of(role(2L, "STUDENT", 0)));
        when(permissionRepository.findAllById(Set.of(1L, 999L)))
                .thenReturn(List.of(permission(1L, "menu:dashboard", 0)));

        assertThrows(AuthException.class,
                () -> service.assignRolePermissions(2L, Set.of(1L, 999L), 9L, "127.0.0.1"));
        verify(rolePermissionRepository, never()).deleteByRoleId(anyLong());
    }

    @Test
    void assignRolePermissionsReplacesSetAndRevokesRoleUsers() {
        when(roleRepository.findById(2L)).thenReturn(Optional.of(role(2L, "STUDENT", 0)));
        when(permissionRepository.findAllById(Set.of(1L, 11L)))
                .thenReturn(List.of(permission(1L, "menu:dashboard", 0),
                        permission(11L, "order:create", 0)));
        when(userRoleRepository.findByRoleId(2L)).thenReturn(List.of(userRole(8L, 2L)));
        when(tokenSessionService.revokeAll(8L, "PERMISSION_CHANGED")).thenReturn(1);

        service.assignRolePermissions(2L, Set.of(1L, 11L), 9L, "127.0.0.1");

        verify(rolePermissionRepository).deleteByRoleId(2L);
        verify(rolePermissionRepository, org.mockito.Mockito.times(2)).save(any(RolePermission.class));
        verify(tokenSessionService).revokeAll(8L, "PERMISSION_CHANGED");
    }

    // ======================== 测试数据 ========================

    private RoleUpsertRequest roleReq(String code, String name, String description) {
        RoleUpsertRequest req = new RoleUpsertRequest();
        req.setCode(code);
        req.setName(name);
        req.setDescription(description);
        return req;
    }

    private PermissionUpsertRequest permissionReq(String code, String name, String type) {
        PermissionUpsertRequest req = new PermissionUpsertRequest();
        req.setCode(code);
        req.setName(name);
        req.setType(type);
        return req;
    }

    private Role role(Long id, String code, int deleted) {
        Role role = new Role();
        role.setId(id);
        role.setCode(code);
        role.setName(code);
        role.setIsDeleted(deleted);
        return role;
    }

    private Permission permission(Long id, String code, int deleted) {
        Permission permission = new Permission();
        permission.setId(id);
        permission.setCode(code);
        permission.setName(code);
        permission.setType("API");
        permission.setSortNo(0);
        permission.setIsDeleted(deleted);
        return permission;
    }

    private User user(Long id, String role) {
        User user = new User();
        user.setId(id);
        user.setRole(role);
        user.setIsDeleted(0);
        return user;
    }

    private UserRole userRole(Long userId, Long roleId) {
        UserRole userRole = new UserRole();
        userRole.setUserId(userId);
        userRole.setRoleId(roleId);
        return userRole;
    }

    private RolePermission rolePermission(Long roleId, Long permissionId) {
        RolePermission relation = new RolePermission();
        relation.setRoleId(roleId);
        relation.setPermissionId(permissionId);
        return relation;
    }
}
