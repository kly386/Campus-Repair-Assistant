package com.example.campusrepair.service;

import com.example.campusrepair.dto.ClientInfo;
import com.example.campusrepair.dto.LoginResult;
import com.example.campusrepair.entity.User;
import com.example.campusrepair.exception.AuthException;
import com.example.campusrepair.exception.ErrorCode;
import com.example.campusrepair.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.crypto.bcrypt.BCrypt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 统一认证服务。
 *
 * <p>四种登录方式最终都走 {@link #completeLogin}：检查账号锁定状态、签发
 * access/refresh Token、建立可吊销会话、加载动态 RBAC 权限并写登录审计。
 * 密码错误计数和锁定使用独立事务，保证失败记录不会因 401/423 异常回滚。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AuthService {

    private static final Pattern PHONE_PATTERN = Pattern.compile("^1[3-9]\\d{9}$");
    private static final Pattern EMAIL_PATTERN = Pattern.compile(
            "^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$");

    private final UserRepository userRepository;
    private final UserRegistrationService userRegistrationService;
    private final AuthCodeService authCodeService;
    private final AccountLockService accountLockService;
    private final PermissionService permissionService;
    private final TokenSessionService tokenSessionService;
    private final AuthAuditService auditService;
    private final SmsCodeSender smsCodeSender;
    private final EmailCodeSender emailSender;
    private final WechatLoginService wechatLoginService;

    // ======================== 0. 账号密码注册 ========================

    /**
     * 自助注册（账号密码）：校验图形验证码、两次密码一致、用户名与学号唯一后创建 STUDENT 账号。
     */
    public void registerByPassword(String username, String studentNo, String realName, String rawPassword,
                                   String confirmPassword, String captchaId, String captchaCode) {
        if (!StringUtils.hasText(username) || !StringUtils.hasText(studentNo)
                || !StringUtils.hasText(realName) || !StringUtils.hasText(rawPassword)) {
            throw AuthException.badRequest("用户名、学号、姓名和密码不能为空",
                    ErrorCode.VALIDATION_ERROR, ErrorCode.CHANNEL_AUTH);
        }
        if (!rawPassword.equals(confirmPassword)) {
            throw AuthException.badRequest("两次输入的密码不一致",
                    ErrorCode.VALIDATION_ERROR, ErrorCode.CHANNEL_AUTH);
        }
        if (!authCodeService.verifyCaptcha(captchaId, captchaCode)) {
            throw AuthException.badRequest("图形验证码错误或已过期",
                    ErrorCode.CAPTCHA_INVALID, ErrorCode.CHANNEL_AUTH);
        }
        String normalized = username.trim();
        if (userRepository.existsByUsername(normalized)) {
            throw AuthException.badRequest("用户名已被注册，请更换",
                    ErrorCode.VALIDATION_ERROR, ErrorCode.CHANNEL_AUTH);
        }
        String normalizedStudentNo = studentNo.trim();
        if (userRepository.existsByStudentNo(normalizedStudentNo)) {
            throw AuthException.badRequest("该学号已被注册，请核对",
                    ErrorCode.VALIDATION_ERROR, ErrorCode.CHANNEL_AUTH);
        }
        userRegistrationService.registerWithPassword(normalized, normalizedStudentNo, realName.trim(),
                rawPassword, "STUDENT", null, null);
    }

    /**
     * 忘记密码（学生）：学号 + 姓名 + 图形验证码校验身份后重置密码，
     * 并吊销该用户全部历史会话，确保旧 Token 立即失效。
     */
    @Transactional
    public void resetPasswordByStudent(String studentNo, String realName, String rawPassword,
                                       String confirmPassword, String captchaId, String captchaCode) {
        if (!StringUtils.hasText(studentNo) || !StringUtils.hasText(realName)) {
            throw AuthException.badRequest("学号和姓名不能为空",
                    ErrorCode.VALIDATION_ERROR, ErrorCode.CHANNEL_AUTH);
        }
        if (!StringUtils.hasText(rawPassword) || !rawPassword.equals(confirmPassword)) {
            throw AuthException.badRequest("两次输入的新密码不一致",
                    ErrorCode.VALIDATION_ERROR, ErrorCode.CHANNEL_AUTH);
        }
        if (!authCodeService.verifyCaptcha(captchaId, captchaCode)) {
            throw AuthException.badRequest("图形验证码错误或已过期",
                    ErrorCode.CAPTCHA_INVALID, ErrorCode.CHANNEL_AUTH);
        }
        User user = userRepository.findByStudentNoAndIsDeleted(studentNo.trim(), 0)
                .orElseThrow(() -> AuthException.badRequest("学号与姓名不匹配，无法重置",
                        ErrorCode.VALIDATION_ERROR, ErrorCode.CHANNEL_AUTH));
        if (!realName.trim().equals(user.getRealName())) {
            throw AuthException.badRequest("学号与姓名不匹配，无法重置",
                    ErrorCode.VALIDATION_ERROR, ErrorCode.CHANNEL_AUTH);
        }
        user.setPassword(BCrypt.hashpw(rawPassword, BCrypt.gensalt()));
        // 递增令牌版本，并显式吊销全部会话，确保旧 Token 立即失效
        user.setTokenVersion((user.getTokenVersion() == null ? 0L : user.getTokenVersion()) + 1);
        userRepository.save(user);
        int revoked = tokenSessionService.revokeAll(user.getId(), "PASSWORD_RESET");
        auditService.audit("PASSWORD_RESET", user.getId(), user.getId(), null,
                "学生通过学号+姓名重置密码，吊销会话 " + revoked + " 个", null);
    }

    // ======================== 1. 账号密码登录 ========================

    public LoginResult loginByPassword(String username, String rawPassword,
                                       String captchaId, String captchaCode, ClientInfo client) {
        //1. 基础（用户名+密码）非空
        if (!StringUtils.hasText(username) || !StringUtils.hasText(rawPassword)) {
            throw AuthException.badRequest("用户名和密码不能为空",
                    ErrorCode.VALIDATION_ERROR, ErrorCode.CHANNEL_AUTH);
        }
        //2.校验图形验证码
        if (!authCodeService.verifyCaptcha(captchaId, captchaCode)) {
            auditService.recordLogin(null, "PASSWORD", username, client, false, "图形验证码错误或已过期");
            throw AuthException.badRequest("图形验证码错误或已过期",
                    ErrorCode.CAPTCHA_INVALID, ErrorCode.CHANNEL_AUTH);
        }
        //3.根据用户查用户名 表示按用户名查询，并且只查 `is_deleted = 0` （没有被删除的）的用户
        User user = userRepository.findByUsernameAndIsDeleted(username.trim(), 0).orElse(null);
        if (user == null) {
            auditService.recordLogin(null, "PASSWORD", username, client, false, "账号或密码错误");
            throw AuthException.unauthorized("账号或密码错误");
        }
        //4.判断账号是否已锁定（达到错误次数5次后，账号在锁定期10分钟内不能继续尝试）
        accountLockService.assertLoginAllowed(user);
        if (!passwordMatches(user, rawPassword)) {
            AccountLockService.FailureOutcome outcome = accountLockService.recordPasswordFailure(user, client);
            auditService.recordLogin(user.getId(), "PASSWORD", username, client, false,
                    outcome.locked() ? "连续密码错误，账号锁定" : "密码错误");
            if (outcome.locked()) {
                throw AuthException.accountLocked(outcome.lockRemainingMinutes());
            }
            throw AuthException.of(org.springframework.http.HttpStatus.UNAUTHORIZED,
                    "账号或密码错误，还可尝试 " + outcome.remainingAttempts() + " 次",
                    ErrorCode.INVALID_CREDENTIALS, ErrorCode.CHANNEL_AUTH, false,
                    Map.of("remainingAttempts", outcome.remainingAttempts()));
        }

        accountLockService.clearPasswordFailures(user);
        return completeLogin(user, "PASSWORD", client);
    }

    /**5.比对密码 兼容历史 明文密码；命中后立即升级为 BCrypt，防止后续继续泄露明文。 */
    private boolean passwordMatches(User user, String rawPassword) {
        String stored = user.getPassword(); //即数据库保存的密码
        //**BCrypt 负责把密码变成一串无法直接还原的哈希；登录时用 `checkpw()` 判断用户输入的密码是否正确。**
        //情况1：数据库已经是 BCrypt BCrypt 生成的密码通常以 `$2a$`、`$2b$` 等开头，所以这里用 `$2` 判断它是不是 BCrypt 哈希。
        if (stored != null && stored.startsWith("$2")) {
            return BCrypt.checkpw(rawPassword, stored);
        }
        //情况2：数据库还是历史明文
        if (stored != null && stored.equals(rawPassword)) {
            user.setPassword(BCrypt.hashpw(rawPassword, BCrypt.gensalt()));
            //相等，说明密码正确，随后立即升级
            userRepository.save(user);
            log.info("用户 {} 的明文密码已升级为 BCrypt", user.getId());
            return true;
        }
        return false;
    }

    /**
     * 统一验证码发送入口，按前端 type 分发到手机短信或邮箱发送器。
     */
    public CodeSendResult sendVerificationCode(String type, String target) {
        String normalizedType = type == null ? "" : type.trim().toUpperCase();
        return switch (normalizedType) {
            case "PHONE", "SMS" -> sendSmsCode(target);
            case "EMAIL" -> sendEmailCode(target);
            default -> throw AuthException.badRequest("不支持的验证码类型: " + type,
                    ErrorCode.CODE_TYPE_UNSUPPORTED, ErrorCode.CHANNEL_AUTH);
        };
    }

    // ======================== 2. 短信验证码登录 ========================

    public CodeSendResult sendSmsCode(String phone) {
        validatePhone(phone);
        String code = authCodeService.generateSmsCode(phone);
        try {
            smsCodeSender.send(phone, code);
        } catch (RuntimeException e) {
            authCodeService.verifySmsCode(phone, code);
            throw e;
        }
        return new CodeSendResult(smsCodeSender.isMock() ? code : null, smsCodeSender.isMock());
    }

    public LoginResult loginBySms(String phone, String code, ClientInfo client) {
        validatePhone(phone);
        User user = findByPhoneWithBlindIndex(phone);
        if (user != null) {
            accountLockService.assertLoginAllowed(user);
        }
        if (!authCodeService.verifySmsCode(phone, code)) {
            auditService.recordLogin(user == null ? null : user.getId(), "SMS", phone,
                    client, false, "短信验证码错误或已过期");
throw AuthException.unauthorized("验证码错误或已过期", ErrorCode.CODE_INVALID,
                    ErrorCode.CHANNEL_SMS);
        }
        User resolved = user != null ? user : userRegistrationService.register(
                "sms_" + randomSuffix(), "学生-" + phone.substring(7), "STUDENT", phone, null, null);
        return completeLogin(resolved, "SMS", client);
    }

    // ======================== 3. 邮箱验证码登录 ========================

    public CodeSendResult sendEmailCode(String email) {
        validateEmail(email);
        String normalized = email.trim().toLowerCase();
        String code = authCodeService.generateEmailCode(normalized);
        try {
            emailSender.send(normalized, code);
        } catch (RuntimeException e) {
            authCodeService.verifyEmailCode(normalized, code);
            throw e;
        }
        return new CodeSendResult(emailSender.isMock() ? code : null, emailSender.isMock());
    }

    public LoginResult loginByEmail(String email, String code, ClientInfo client) {
        validateEmail(email);
        String normalized = email.trim().toLowerCase();
        User user = findByEmailWithBlindIndex(normalized);
        if (user != null) {
            accountLockService.assertLoginAllowed(user);
        }
        if (!authCodeService.verifyEmailCode(normalized, code)) {
            auditService.recordLogin(user == null ? null : user.getId(), "EMAIL", normalized,
                    client, false, "邮箱验证码错误或已过期");
throw AuthException.unauthorized("验证码错误或已过期", ErrorCode.CODE_INVALID,
                    ErrorCode.CHANNEL_EMAIL);
        }
        User resolved = user != null ? user : userRegistrationService.register(
                "email_" + randomSuffix(), "邮箱用户", "STUDENT", null, normalized, null);
        return completeLogin(resolved, "EMAIL", client);
    }

    // ======================== 4. 微信扫码登录 ========================

    /**
     * 扫码确认后签发 Token。consumeConfirmed 保证同一扫码会话只成功一次，
     * 后续轮询返回 USED，不会重复签发。
     */
    public LoginResult finalizeWxLogin(String uuid, ClientInfo client) {
        String openid = wechatLoginService.consumeConfirmed(uuid);
        if (!StringUtils.hasText(openid)) {
            throw AuthException.badRequest("二维码未确认、已过期或已被使用");
        }
        User user = findByWxOpenidWithBlindIndex(openid);
        if (user != null) {
            accountLockService.assertLoginAllowed(user);
        }
        User resolved = user != null ? user : userRegistrationService.register(
                "wx_" + randomSuffix(), "微信用户", "STUDENT", null, null, openid);
        return completeLogin(resolved, "WECHAT", client);
    }

    private User findByPhoneWithBlindIndex(String phone) {
        String hash = com.example.campusrepair.security.BlindIndexUtil.hmac(phone.trim());
        if (hash != null) {
            var byHash = userRepository.findByPhoneHashAndIsDeleted(hash, 0);
            if (byHash.isPresent()) {
                return byHash.get();
            }
        }
        return userRepository.findByPhoneAndIsDeleted(phone, 0).orElse(null);
    }

    private User findByEmailWithBlindIndex(String normalizedEmail) {
        String hash = com.example.campusrepair.security.BlindIndexUtil.hmac(normalizedEmail.trim().toLowerCase());
        if (hash != null) {
            var byHash = userRepository.findByEmailHashAndIsDeleted(hash, 0);
            if (byHash.isPresent()) {
                return byHash.get();
            }
        }
        return userRepository.findByEmailAndIsDeleted(normalizedEmail, 0).orElse(null);
    }

    private User findByWxOpenidWithBlindIndex(String openid) {
        String hash = com.example.campusrepair.security.BlindIndexUtil.hmac(openid.trim());
        if (hash != null) {
            var byHash = userRepository.findByWxHashAndIsDeleted(hash, 0);
            if (byHash.isPresent()) {
                return byHash.get();
            }
        }
        return userRepository.findByWxOpenidAndIsDeleted(openid, 0).orElse(null);
    }

    // ======================== 5. 刷新与退出 ========================

    public LoginResult refresh(String refreshToken, ClientInfo client) {
        if (!StringUtils.hasText(refreshToken)) {
            throw AuthException.unauthorized("刷新凭证不能为空");
        }
        TokenSessionService.RefreshedToken refreshed = tokenSessionService.refresh(refreshToken, client);
        User user = userRepository.findByIdAndIsDeleted(refreshed.userId(), 0)
                .orElseThrow(() -> AuthException.unauthorized("用户不存在或已删除"));
        accountLockService.assertLoginAllowed(user);
        PermissionService.AccessProfile profile = permissionService.loadProfile(user.getId());
        auditService.recordLogin(user.getId(), "REFRESH", user.getUsername(), client, true, null);
        return buildLoginResult(user, refreshed.accessToken(), refreshed.refreshToken(),
                refreshed.expiresIn(), profile);
    }

    public void logout(String sessionId, Long userId, ClientInfo client) {
        tokenSessionService.revoke(sessionId, "LOGOUT");
        auditService.audit("LOGOUT", userId, userId, null, "用户主动退出，会话 " + sessionId, client.ip());
    }

    // ======================== 通用内部逻辑 ========================
    //完成登录
    private LoginResult completeLogin(User user, String loginType, ClientInfo client) {
        accountLockService.assertLoginAllowed(user); //检查用户状态（管理员禁用+锁定解锁）
        //创建登录会话和token
        TokenSessionService.TokenBundle tokens = tokenSessionService.createSession(user, client);
        //加载角色权限和菜单
        PermissionService.AccessProfile profile = permissionService.loadProfile(user.getId());
        //更新最后登录时间
        user.setLastLoginAt(LocalDateTime.now());
        if (!profile.roles().isEmpty()) {
            user.setRole(profile.roles().iterator().next());
        }
        //保存在user表
        userRepository.save(user);
        //成功登录审计
        auditService.recordLogin(user.getId(), loginType,
                loginType.equals("SMS") ? user.getPhone()
                        : loginType.equals("EMAIL") ? user.getEmail() : user.getUsername(),
                client, true, null);
        //组装成功返回最后结果
        return buildLoginResult(user, tokens.accessToken(), tokens.refreshToken(),
                tokens.expiresIn(), profile);
    }

    private LoginResult buildLoginResult(User user, String accessToken, String refreshToken,
                                         long expiresIn, PermissionService.AccessProfile profile) {
        //确定主角色
        String primaryRole = profile.roles().stream().findFirst().orElse(user.getRole());
        //把数据转进LoginResult  登录凭证 用户信息 授权信息
        return new LoginResult(accessToken, accessToken, refreshToken, "Bearer", expiresIn,
                user.getId(), user.getUsername(), user.getRealName(), primaryRole,
                List.copyOf(profile.roles()), profile.permissions(), profile.menus());
    }


    private String randomSuffix() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 10);
    }

    private void validatePhone(String phone) {
        if (!StringUtils.hasText(phone) || !PHONE_PATTERN.matcher(phone.trim()).matches()) {
            throw AuthException.badRequest("手机号格式不正确",
                    ErrorCode.SMS_TARGET_INVALID, ErrorCode.CHANNEL_SMS);
        }
    }

    private void validateEmail(String email) {
        if (!StringUtils.hasText(email) || !EMAIL_PATTERN.matcher(email.trim()).matches()) {
            throw AuthException.badRequest("邮箱格式不正确",
                    ErrorCode.EMAIL_TARGET_INVALID, ErrorCode.CHANNEL_EMAIL);
        }
    }

    public record CodeSendResult(String mockCode, boolean mock) {
    }
}
