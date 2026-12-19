package com.example.campusrepair;

import com.example.campusrepair.entity.Permission;
import com.example.campusrepair.entity.Role;
import com.example.campusrepair.entity.UserRole;
import com.example.campusrepair.repository.PermissionRepository;
import com.example.campusrepair.repository.RoleRepository;
import com.example.campusrepair.repository.UserRoleRepository;
import com.example.campusrepair.service.PermissionService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PermissionServiceTest {

    @Mock
    private UserRoleRepository userRoleRepository;
    @Mock
    private RoleRepository roleRepository;
    @Mock
    private PermissionRepository permissionRepository;

    @InjectMocks
    private PermissionService permissionService;

    @Test
    void returnsRolePermissionsAndMenuTree() {
        when(userRoleRepository.findByUserId(2L)).thenReturn(List.of(userRole(2L, 2L)));
        when(roleRepository.findAllById(List.of(2L))).thenReturn(List.of(role(2L, "STUDENT", 0)));
        Permission menu = permission(2L, "menu:orders", "MENU", 2);
        menu.setRoutePath("/orders");
        Permission api = permission(12L, "order:read", "API", 11);
        when(permissionRepository.findEnabledByRoleIds(List.of(2L))).thenReturn(List.of(menu, api));

        PermissionService.AccessProfile profile = permissionService.loadProfile(2L);

        assertEquals(Set.of("STUDENT"), profile.roles());
        assertEquals(Set.of("menu:orders", "order:read"), profile.permissions());
        assertEquals(1, profile.menus().size());
        assertEquals("menu:orders", profile.menus().get(0).code());
        assertEquals("/orders", profile.menus().get(0).path());
    }

    @Test
    void superPermissionExpandsAllPermissionsExceptWorkerWorkbenchMenu() {
        when(userRoleRepository.findByUserId(1L)).thenReturn(List.of(userRole(1L, 1L)));
        when(roleRepository.findAllById(List.of(1L))).thenReturn(List.of(role(1L, "ADMIN", 0)));
        Permission superPermission = permission(40L, "*:*", "API", 99);
        when(permissionRepository.findEnabledByRoleIds(List.of(1L))).thenReturn(List.of(superPermission));
        Permission workbench = permission(60L, "menu:workbench", "MENU", 100);
        Permission dashboard = permission(1L, "menu:dashboard", "MENU", 1);
        Permission roleCreate = permission(42L, "system:role:create", "API", 42);
        when(permissionRepository.findByIsDeletedOrderBySortNoAscIdAsc(0))
                .thenReturn(List.of(dashboard, superPermission, roleCreate, workbench));

        PermissionService.AccessProfile profile = permissionService.loadProfile(1L);

        assertTrue(profile.permissions().contains("*:*"));
        assertTrue(profile.permissions().contains("system:role:create"));
        assertTrue(profile.permissions().contains("menu:dashboard"));
        assertFalse(profile.permissions().contains("menu:workbench"));
        assertEquals("menu:dashboard", profile.menus().get(0).code());
    }

    @Test
    void userWithoutRolesGetsEmptyProfile() {
        when(userRoleRepository.findByUserId(99L)).thenReturn(List.of());

        PermissionService.AccessProfile profile = permissionService.loadProfile(99L);

        assertTrue(profile.roles().isEmpty());
        assertTrue(profile.permissions().isEmpty());
        assertTrue(profile.menus().isEmpty());
    }

    private UserRole userRole(Long userId, Long roleId) {
        UserRole relation = new UserRole();
        relation.setUserId(userId);
        relation.setRoleId(roleId);
        return relation;
    }

    private Role role(Long id, String code, int deleted) {
        Role role = new Role();
        role.setId(id);
        role.setCode(code);
        role.setName(code);
        role.setIsDeleted(deleted);
        return role;
    }

    private Permission permission(Long id, String code, String type, int sortNo) {
        Permission permission = new Permission();
        permission.setId(id);
        permission.setCode(code);
        permission.setName(code);
        permission.setType(type);
        permission.setSortNo(sortNo);
        permission.setIsDeleted(0);
        return permission;
    }
}
