package com.ds.system.routers;

import com.ds.system.auth.CurrentUser;
import com.ds.system.auth.JwtService;
import com.ds.system.config.AppSettings;
import com.ds.system.core.Desensitize;
import com.ds.system.core.PasswordHasher;
import com.ds.system.data.UserStore;
import com.ds.system.model.User;
import com.ds.system.model.UserContext;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * 登录路由(对齐 Python 版 app.auth.router):POST /api/auth/login + GET /api/auth/me。
 *
 * <p>安全约定(与 Python 版一致):
 * <ul>
 *   <li>用户名不存在 / 密码错误返回同一条 401 文案,不泄露"该用户是否存在";</li>
 *   <li>密码用 PBKDF2-HMAC-SHA256 与存储哈希比对(与种子数据同一算法);</li>
 *   <li>校验通过签发 JWT(HS256),返回 token + 过期秒数 + 用户信息;</li>
 *   <li>email/phone 一律脱敏后返回,原始值不进响应。</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private static final Logger log = LoggerFactory.getLogger(AuthController.class);

    private static final String INVALID_CREDENTIALS = "用户名或密码错误";

    private final UserStore userStore;
    private final JwtService jwtService;
    private final AppSettings settings;

    public AuthController(UserStore userStore, JwtService jwtService, AppSettings settings) {
        this.userStore = userStore;
        this.jwtService = jwtService;
        this.settings = settings;
    }

    /** 登录入参(对齐 Python 版 LoginRequest)。 */
    public static class LoginRequest {
        @NotBlank(message = "用户名不能为空")
        private String username;
        @NotBlank(message = "密码不能为空")
        private String password;

        public LoginRequest() {
        }

        public String getUsername() {
            return username;
        }

        public void setUsername(String username) {
            this.username = username;
        }

        public String getPassword() {
            return password;
        }

        public void setPassword(String password) {
            this.password = password;
        }
    }

    /** 登录响应(对齐 Python 版 TokenResponse,新增 role / role_label / vip_level / vip_label)。 */
    public static class TokenResponse {
        private String accessToken;
        private Integer expiresIn;
        private String userId;
        private String username;
        private String email;
        private String phone;
        private String role;
        private String roleLabel;
        /** 会员等级编码与中文名(前端顶栏徽标展示)。 */
        private String vipLevel;
        private String vipLabel;

        public TokenResponse(String accessToken, Integer expiresIn, String userId,
                             String username, String email, String phone,
                             String role, String roleLabel,
                             String vipLevel, String vipLabel) {
            this.accessToken = accessToken;
            this.expiresIn = expiresIn;
            this.userId = userId;
            this.username = username;
            this.email = email;
            this.phone = phone;
            this.role = role;
            this.roleLabel = roleLabel;
            this.vipLevel = vipLevel;
            this.vipLabel = vipLabel;
        }

        public String getAccessToken() {
            return accessToken;
        }

        public Integer getExpiresIn() {
            return expiresIn;
        }

        public String getUserId() {
            return userId;
        }

        public String getUsername() {
            return username;
        }

        public String getEmail() {
            return email;
        }

        public String getPhone() {
            return phone;
        }

        public String getRole() {
            return role;
        }

        public String getRoleLabel() {
            return roleLabel;
        }

        public String getVipLevel() {
            return vipLevel;
        }

        public String getVipLabel() {
            return vipLabel;
        }
    }

    @PostMapping("/login")
    public TokenResponse login(@Valid @RequestBody LoginRequest req) {
        User user = userStore.getUserByUsername(req.getUsername().trim());
        if (user == null || !PasswordHasher.verifyPassword(req.getPassword(), user.getPasswordHash())) {
            log.warn("[登录] 失败 | username={}", req.getUsername());
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, INVALID_CREDENTIALS);
        }
        String token = jwtService.createAccessToken(user.getUserId(), user.getUsername(),
                user.getRole(), null);
        log.info("[登录] 成功 | user_id={} | username={} | role={} | vip={}",
                user.getUserId(), user.getUsername(), user.getRole().code(),
                user.getVipLevel().code());
        return new TokenResponse(
                token,
                settings.getJwtExpireMinutes() * 60,
                user.getUserId(),
                user.getUsername(),
                maskOrEmpty(Desensitize::maskEmail, user.getEmail()),
                maskOrEmpty(Desensitize::maskPhone, user.getPhone()),
                user.getRole().code(),
                user.getRole().label(),
                user.getVipLevel().code(),
                user.getVipLevel().label());
    }

    /**
     * 当前登录用户信息(前端展示用户名 / 校验 token 有效性 / 角色门控)。
     * email/phone 为脱敏值,原始值不进响应(与 Python 版一致)。
     */
    @GetMapping("/me")
    public Map<String, Object> me(@CurrentUser UserContext user) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("user_id", user.getUserId());
        out.put("user_name", user.getUserName());
        out.put("role", user.getRole().code());
        out.put("role_label", user.getRole().label());
        out.put("vip_level", user.getVipLevel().code());
        out.put("vip_label", user.getVipLevel().label());
        out.put("email", maskOrEmpty(Desensitize::maskEmail, user.getEmail()));
        out.put("phone", maskOrEmpty(Desensitize::maskPhone, user.getPhone()));
        return out;
    }

    private static String maskOrEmpty(java.util.function.Function<String, String> masker, String value) {
        return value == null || value.isBlank() ? "" : masker.apply(value);
    }
}
