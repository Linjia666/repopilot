package com.lin.repopilot.service;

import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.mapper.AppUserMapper;
import com.lin.repopilot.model.dto.CreateUserRequest;
import com.lin.repopilot.model.dto.UpdateUserRequest;
import com.lin.repopilot.model.dto.UserView;
import com.lin.repopilot.model.entity.AppUser;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/**
 * User account management and bootstrap. Password hashes are BCrypt and are never returned by any
 * view or written to logs. Only enabled ADMIN count is used to protect the last administrator.
 */
@Service
public class AppUserService {

    public static final String ROLE_ADMIN = "ADMIN";
    public static final String ROLE_REVIEWER = "REVIEWER";
    public static final String ROLE_OPERATOR = "OPERATOR";
    public static final String ROLE_VIEWER = "VIEWER";
    public static final Set<String> ROLES = Set.of(ROLE_ADMIN, ROLE_REVIEWER, ROLE_OPERATOR, ROLE_VIEWER);
    public static final int MIN_PASSWORD_LENGTH = 12;
    public static final int MAX_PASSWORD_LENGTH = 128;
    private static final Pattern USERNAME_PATTERN = Pattern.compile("[A-Za-z0-9._-]{3,64}");
    private static final Logger log = LoggerFactory.getLogger(AppUserService.class);

    private final AppUserMapper userMapper;
    private final PasswordEncoder passwordEncoder;

    public AppUserService(AppUserMapper userMapper, PasswordEncoder passwordEncoder) {
        this.userMapper = userMapper;
        this.passwordEncoder = passwordEncoder;
    }

    public List<UserView> listUsers() {
        List<UserView> views = new ArrayList<>();
        for (AppUser user : userMapper.findAll()) {
            views.add(toView(user));
        }
        return views;
    }

    public UserView createUser(CreateUserRequest request) {
        if (request == null) {
            throw new BizException(ErrorCode.INVALID_PARAMETER, "请求体不能为空");
        }
        String username = validateUsername(request.username());
        String password = validatePassword(request.password());
        String role = validateRole(request.role());
        boolean enabled = request.enabled() == null || request.enabled();
        if (userMapper.findByUsername(username) != null) {
            throw new BizException(ErrorCode.USERNAME_EXISTS, "用户名已存在：" + username);
        }
        AppUser user = new AppUser();
        user.setUsername(username);
        user.setPasswordHash(passwordEncoder.encode(password));
        user.setRole(role);
        user.setEnabled(enabled);
        try {
            userMapper.insert(user);
        } catch (DuplicateKeyException e) {
            throw new BizException(ErrorCode.USERNAME_EXISTS, "用户名已存在：" + username);
        }
        return toView(userMapper.findById(user.getId()));
    }

    public UserView updateUser(Long id, UpdateUserRequest request, String currentUsername) {
        if (request == null) {
            throw new BizException(ErrorCode.INVALID_PARAMETER, "请求体不能为空");
        }
        AppUser existing = userMapper.findById(id);
        if (existing == null) {
            throw new BizException(ErrorCode.USER_NOT_FOUND, "用户不存在");
        }
        String newRole = request.role() == null ? existing.getRole() : validateRole(request.role());
        boolean currentEnabled = Boolean.TRUE.equals(existing.getEnabled());
        boolean newEnabled = request.enabled() == null ? currentEnabled : request.enabled();
        if (!newEnabled && existing.getUsername().equals(currentUsername)) {
            throw new BizException(ErrorCode.USER_OPERATION_NOT_ALLOWED, "不能禁用当前登录账号");
        }
        boolean wasEnabledAdmin = ROLE_ADMIN.equals(existing.getRole()) && currentEnabled;
        boolean willRemainEnabledAdmin = ROLE_ADMIN.equals(newRole) && newEnabled;
        if (wasEnabledAdmin && !willRemainEnabledAdmin && userMapper.countEnabledAdmins() <= 1) {
            throw new BizException(ErrorCode.USER_OPERATION_NOT_ALLOWED, "不能禁用或降级最后一个管理员");
        }
        String newPasswordHash = null;
        if (request.password() != null) {
            newPasswordHash = passwordEncoder.encode(validatePassword(request.password()));
        }
        if (!newRole.equals(existing.getRole()) || newEnabled != currentEnabled) {
            userMapper.updateRoleAndEnabled(id, newRole, newEnabled);
        }
        if (newPasswordHash != null) {
            userMapper.updatePasswordHash(id, newPasswordHash);
        }
        return toView(userMapper.findById(id));
    }

    /**
     * Creates the initial ADMIN only when the table is completely empty and both environment
     * values are present with a valid username and a password of at least 12 characters. Never
     * throws for invalid or missing input and never resets an existing account.
     */
    public void bootstrapAdmin(String rawUsername, String password) {
        if (userMapper.countAll() > 0) {
            log.info("app_user 已存在账号，跳过初始管理员创建（忽略环境变量）");
            return;
        }
        String username = rawUsername == null ? "" : rawUsername.trim();
        if (username.isEmpty() || password == null || password.isEmpty()) {
            log.warn("app_user 为空且未配置 REPOPILOT_ADMIN_USERNAME / REPOPILOT_ADMIN_PASSWORD，未创建初始管理员");
            return;
        }
        if (!USERNAME_PATTERN.matcher(username).matches()) {
            log.error("REPOPILOT_ADMIN_USERNAME 不合法（需 3-64 位字母、数字、点、下划线或连字符），未创建初始管理员");
            return;
        }
        if (password.length() < MIN_PASSWORD_LENGTH || password.length() > MAX_PASSWORD_LENGTH) {
            log.error("REPOPILOT_ADMIN_PASSWORD 长度不满足要求（12-128），未创建初始管理员");
            return;
        }
        AppUser user = new AppUser();
        user.setUsername(username);
        user.setPasswordHash(passwordEncoder.encode(password));
        user.setRole(ROLE_ADMIN);
        user.setEnabled(true);
        try {
            userMapper.insert(user);
            log.info("已创建初始管理员账号: {}", username);
        } catch (DuplicateKeyException e) {
            log.warn("初始管理员账号已存在，跳过创建: {}", username);
        }
    }

    private static String validateUsername(String raw) {
        String username = raw == null ? "" : raw.trim();
        if (!USERNAME_PATTERN.matcher(username).matches()) {
            throw new BizException(ErrorCode.INVALID_PARAMETER,
                    "用户名需为 3-64 位字母、数字、点、下划线或连字符");
        }
        return username;
    }

    private static String validatePassword(String password) {
        if (password == null || password.length() < MIN_PASSWORD_LENGTH || password.length() > MAX_PASSWORD_LENGTH) {
            throw new BizException(ErrorCode.INVALID_PARAMETER, "密码长度需为 12-128 个字符");
        }
        return password;
    }

    private static String validateRole(String rawRole) {
        String role = rawRole == null ? "" : rawRole.trim().toUpperCase(Locale.ROOT);
        if (!ROLES.contains(role)) {
            throw new BizException(ErrorCode.INVALID_PARAMETER, "角色需为 ADMIN / REVIEWER / OPERATOR / VIEWER 之一");
        }
        return role;
    }

    private static UserView toView(AppUser user) {
        return new UserView(user.getId(), user.getUsername(), user.getRole(),
                Boolean.TRUE.equals(user.getEnabled()), user.getCreatedAt(), user.getUpdatedAt());
    }
}
