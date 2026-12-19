package com.example.campusrepair;

import com.example.campusrepair.entity.User;
import com.example.campusrepair.exception.AuthException;
import com.example.campusrepair.repository.UserRepository;
import com.example.campusrepair.service.AccountLockService;
import com.example.campusrepair.service.AuthAuditService;
import com.example.campusrepair.service.AuthCodeService;
import com.example.campusrepair.service.AuthService;
import com.example.campusrepair.service.EmailCodeSender;
import com.example.campusrepair.service.PermissionService;
import com.example.campusrepair.service.SmsCodeSender;
import com.example.campusrepair.service.TokenSessionService;
import com.example.campusrepair.service.UserRegistrationService;
import com.example.campusrepair.service.WechatLoginService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.bcrypt.BCrypt;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AuthServiceResetPasswordTest {

    @Mock
    private UserRepository userRepository;
    @Mock
    private UserRegistrationService userRegistrationService;
    @Mock
    private AuthCodeService authCodeService;
    @Mock
    private AccountLockService accountLockService;
    @Mock
    private PermissionService permissionService;
    @Mock
    private TokenSessionService tokenSessionService;
    @Mock
    private AuthAuditService auditService;
    @Mock
    private SmsCodeSender smsCodeSender;
    @Mock
    private EmailCodeSender emailSender;
    @Mock
    private WechatLoginService wechatLoginService;

    private AuthService authService;

    @BeforeEach
    void setUp() {
        authService = new AuthService(userRepository, userRegistrationService, authCodeService,
                accountLockService, permissionService, tokenSessionService, auditService,
                smsCodeSender, emailSender, wechatLoginService);
    }

    @Test
    void resetPasswordRevokesAllSessionsAndUpdatesPassword() {
        User user = student();
        user.setTokenVersion(2L);
        when(authCodeService.verifyCaptcha("captcha-1", "ABCD")).thenReturn(true);
        when(userRepository.findByStudentNoAndIsDeleted("2026001", 0)).thenReturn(Optional.of(user));
        when(tokenSessionService.revokeAll(9L, "PASSWORD_RESET")).thenReturn(2);

        authService.resetPasswordByStudent("2026001", "张三", "newPass123", "newPass123",
                "captcha-1", "ABCD");

        assertEquals(3L, user.getTokenVersion());
        assertTrue(BCrypt.checkpw("newPass123", user.getPassword()));
        verify(userRepository).save(user);
        verify(tokenSessionService).revokeAll(9L, "PASSWORD_RESET");
        verify(auditService).audit(eq("PASSWORD_RESET"), eq(9L), eq(9L), isNull(),
                contains("2"), isNull());
    }

    @Test
    void resetPasswordRejectsMismatchedStudentWithoutRevokingSessions() {
        User user = student();
        when(authCodeService.verifyCaptcha("captcha-1", "ABCD")).thenReturn(true);
        when(userRepository.findByStudentNoAndIsDeleted("2026001", 0)).thenReturn(Optional.of(user));

        assertThrows(AuthException.class, () -> authService.resetPasswordByStudent(
                "2026001", "李四", "newPass123", "newPass123", "captcha-1", "ABCD"));

        verify(userRepository, never()).save(user);
        verify(tokenSessionService, never()).revokeAll(eq(9L), anyString());
    }

    private User student() {
        User user = new User();
        user.setId(9L);
        user.setUsername("student");
        user.setStudentNo("2026001");
        user.setRealName("张三");
        user.setTokenVersion(0L);
        return user;
    }
}
