package com.example.campusrepair;

import com.example.campusrepair.config.AuthContext;
import com.example.campusrepair.config.AuthInterceptor;
import com.example.campusrepair.entity.User;
import com.example.campusrepair.exception.AuthException;
import com.example.campusrepair.repository.UserRepository;
import com.example.campusrepair.security.RequirePermission;
import com.example.campusrepair.service.AccountLockService;
import com.example.campusrepair.service.ErrorLogService;
import com.example.campusrepair.service.PermissionService;
import com.example.campusrepair.service.TokenSessionService;
import com.example.campusrepair.util.JwtUtil;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.Claims;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.method.HandlerMethod;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AuthInterceptorTest {

    @Mock
    private JwtUtil jwtUtil;
    @Mock
    private TokenSessionService tokenSessionService;
    @Mock
    private AccountLockService accountLockService;
    @Mock
    private PermissionService permissionService;
    @Mock
    private UserRepository userRepository;
    @Mock
    private ErrorLogService errorLogService;

    private AuthInterceptor interceptor;

    @BeforeEach
    void setUp() {
        interceptor = new AuthInterceptor(jwtUtil, tokenSessionService, accountLockService,
                permissionService, userRepository, errorLogService, new ObjectMapper());
    }

    @AfterEach
    void tearDown() {
        AuthContext.clear();
    }

    @Test
    void missingAuthorizationReturns401() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/orders");
        MockHttpServletResponse response = new MockHttpServletResponse();

        boolean allowed = interceptor.preHandle(request, response, new Object());

        assertFalse(allowed);
        assertEquals(401, response.getStatus());
        assertTrue(response.getContentAsString(StandardCharsets.UTF_8).contains("未登录"));
        verify(tokenSessionService, never()).validateAccess(any(), anyString());
        verify(errorLogService).record(any(AuthException.class), eq(401), any(),
                any(), eq(ErrorLogService.SOURCE_AUTH), eq(false));
    }

    @Test
    void invalidJwtReturns401() throws Exception {
        when(jwtUtil.parse("bad-token")).thenReturn(null);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/orders");
        request.addHeader("Authorization", "Bearer bad-token");
        MockHttpServletResponse response = new MockHttpServletResponse();

        boolean allowed = interceptor.preHandle(request, response, new Object());

        assertFalse(allowed);
        assertEquals(401, response.getStatus());
        verify(tokenSessionService, never()).validateAccess(any(), anyString());
    }

    @Test
    void missingPermissionReturns403() throws Exception {
        HandlerMethod handler = securedHandler();
        stubAuthenticatedUser("sid-1", user(1L, "student"), "order:read");
        MockHttpServletRequest request = authorizedRequest("good-token");
        MockHttpServletResponse response = new MockHttpServletResponse();

        boolean allowed = interceptor.preHandle(request, response, handler);

        assertFalse(allowed);
        assertEquals(403, response.getStatus());
        assertTrue(response.getContentAsString(StandardCharsets.UTF_8).contains("order:create"));
        assertNull(AuthContext.userId());
        verify(errorLogService).record(any(AuthException.class), eq(403), any(),
                any(), eq(ErrorLogService.SOURCE_AUTH), eq(false));
    }

    @Test
    void grantedPermissionAllowsRequestAndClearsContextAfterCompletion() throws Exception {
        HandlerMethod handler = securedHandler();
        stubAuthenticatedUser("sid-1", user(1L, "admin"), "*:*");
        MockHttpServletRequest request = authorizedRequest("good-token");
        MockHttpServletResponse response = new MockHttpServletResponse();

        boolean allowed = interceptor.preHandle(request, response, handler);

        assertTrue(allowed);
        assertEquals(200, response.getStatus());
        assertEquals(1L, AuthContext.userId());
        assertEquals("admin", AuthContext.username());
        verifyNoInteractions(errorLogService);

        interceptor.afterCompletion(request, response, handler, null);
        assertNull(AuthContext.userId());
    }

    // ======================== 测试数据 ========================

    private void stubAuthenticatedUser(String sessionId, User user, String permission) {
        Claims claims = mock(Claims.class);
        when(jwtUtil.parse("good-token")).thenReturn(claims);
        when(tokenSessionService.validateAccess(eq(claims), anyString()))
                .thenReturn(new TokenSessionService.CurrentSession(sessionId, user.getId()));
        when(userRepository.findByIdAndIsDeleted(user.getId(), 0)).thenReturn(Optional.of(user));
        when(permissionService.loadProfile(user.getId())).thenReturn(
                new PermissionService.AccessProfile(Set.of(user.getRole()), Set.of(permission), List.of()));
    }

    private MockHttpServletRequest authorizedRequest(String token) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/orders");
        request.addHeader("Authorization", "Bearer " + token);
        return request;
    }

    private User user(Long id, String username) {
        User user = new User();
        user.setId(id);
        user.setUsername(username);
        user.setRole("ADMIN");
        user.setStatus("ACTIVE");
        user.setIsDeleted(0);
        return user;
    }

    private HandlerMethod securedHandler() throws NoSuchMethodException {
        return new HandlerMethod(new SecuredHandler(),
                SecuredHandler.class.getMethod("create"));
    }

    static class SecuredHandler {
        @RequirePermission("order:create")
        public void create() {
        }
    }
}
