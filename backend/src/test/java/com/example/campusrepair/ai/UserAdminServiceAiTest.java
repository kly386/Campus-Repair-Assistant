package com.example.campusrepair.ai;

import com.example.campusrepair.dto.UserUpdateRequest;
import com.example.campusrepair.dto.UserView;
import com.example.campusrepair.entity.Role;
import com.example.campusrepair.entity.User;
import com.example.campusrepair.entity.UserRole;
import com.example.campusrepair.exception.AuthException;
import com.example.campusrepair.repository.RoleRepository;
import com.example.campusrepair.repository.UserRepository;
import com.example.campusrepair.repository.UserRoleRepository;
import com.example.campusrepair.service.AuthAuditService;
import com.example.campusrepair.service.TokenSessionService;
import com.example.campusrepair.service.UserAdminService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** AI 测试：后台用户列表筛选、状态修改与禁用后会话吊销。 */
@ExtendWith(MockitoExtension.class)
class UserAdminServiceAiTest {

    @Mock
    private UserRepository userRepository;
    @Mock
    private RoleRepository roleRepository;
    @Mock
    private UserRoleRepository userRoleRepository;
    @Mock
    private TokenSessionService tokenSessionService;
    @Mock
    private AuthAuditService auditService;

    @Test
    void usersShouldFilterByKeywordRoleAndStatus() {
        User student = user(1L, "student1", "张三", "STUDENT", "ACTIVE");
        User worker = user(2L, "worker1", "李师傅", "WORKER", "ACTIVE");
        when(userRepository.findAll()).thenReturn(List.of(worker, student));
        when(roleRepository.findAll()).thenReturn(List.of());
        when(userRoleRepository.findAll()).thenReturn(List.of());

        List<UserView> result = service().users("张", "STUDENT", "ACTIVE");

        assertEquals(1, result.size());
        assertEquals(1L, result.get(0).getId());
    }

    @Test
    void updateShouldRejectInvalidStatus() {
        User user = user(1L, "student1", "张三", "STUDENT", "ACTIVE");
        when(userRepository.findByIdAndIsDeleted(1L, 0)).thenReturn(Optional.of(user));
        UserUpdateRequest request = new UserUpdateRequest();
        request.setStatus("DELETED");

        assertThrows(AuthException.class, () -> service().update(1L, request, 99L, "127.0.0.1"));
        verify(userRepository, never()).save(any());
    }

    @Test
    void updateShouldRevokeSessionsWhenDisablingUser() {
        User user = user(1L, "student1", "张三", "STUDENT", "ACTIVE");
        when(userRepository.findByIdAndIsDeleted(1L, 0)).thenReturn(Optional.of(user));
        when(userRepository.save(any(User.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(roleRepository.findAll()).thenReturn(List.of());
        when(userRoleRepository.findAll()).thenReturn(List.of());
        UserUpdateRequest request = new UserUpdateRequest();
        request.setStatus("disabled");
        request.setPhone("13800000000");
        request.setEmail("test@example.com");

        UserView view = service().update(1L, request, 99L, "127.0.0.1");

        assertEquals("DISABLED", view.getStatus());
        assertEquals("13800000000", view.getPhone());
        verify(tokenSessionService).revokeAll(1L, "USER_DISABLED");
        verify(auditService).audit(anyString(), anyLong(), anyLong(), any(), anyString(), anyString());
    }

    @Test
    void updateShouldIncludeRoleInfoInView() {
        User user = user(1L, "student1", "张三", "STUDENT", "ACTIVE");
        Role role = new Role();
        role.setId(2L);
        role.setName("学生");
        role.setIsDeleted(0);
        UserRole userRole = new UserRole();
        userRole.setUserId(1L);
        userRole.setRoleId(2L);
        when(userRepository.findByIdAndIsDeleted(1L, 0)).thenReturn(Optional.of(user));
        when(userRepository.save(any(User.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(roleRepository.findAll()).thenReturn(List.of(role));
        when(userRoleRepository.findAll()).thenReturn(List.of(userRole));
        UserUpdateRequest request = new UserUpdateRequest();
        request.setStatus("ACTIVE");

        UserView view = service().update(1L, request, 99L, "127.0.0.1");

        assertEquals(List.of(2L), view.getRoleIds());
        assertEquals(List.of("学生"), view.getRoleNames());
    }

    private UserAdminService service() {
        return new UserAdminService(userRepository, roleRepository, userRoleRepository,
                tokenSessionService, auditService);
    }

    private User user(Long id, String username, String realName, String role, String status) {
        User user = new User();
        user.setId(id);
        user.setUsername(username);
        user.setRealName(realName);
        user.setRole(role);
        user.setStatus(status);
        user.setIsDeleted(0);
        return user;
    }
}
