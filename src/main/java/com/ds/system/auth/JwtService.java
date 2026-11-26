package com.ds.system.auth;

import com.ds.system.config.AppSettings;
import com.ds.system.data.UserStore;
import com.ds.system.model.User;
import com.ds.system.model.UserContext;
import com.ds.system.model.UserRole;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jws;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;
import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import org.springframework.stereotype.Component;

/**
 * JWT 签发与校验(HS256),对齐 Python 版 app.auth.security:
 * payload: sub(user_id) / username / role(admin|user) / iat / exp;任何失败统一抛 TokenError,由拦截器转 401。
 *
 * <p>密钥兜底:JJWT 要求 HS256 密钥至少 32 字节,这里对配置密钥取 SHA-256 摘要,
 * 任意长度的 JWT_SECRET 都能得到合法强密钥(不改变"泄露即可伪造"的安全语义)。
 */
@Component
public class JwtService {

    /** token 缺失/格式错/签名错/过期/缺字段——统一由拦截器转 401。 */
    public static class TokenError extends Exception {
        public TokenError(String message) {
            super(message);
        }
    }

    private final AppSettings settings;
    private final UserStore userStore;
    private final javax.crypto.SecretKey key;

    public JwtService(AppSettings settings, UserStore userStore) {
        this.settings = settings;
        this.userStore = userStore;
        this.key = buildKey(settings.getJwtSecret());
    }

    private static javax.crypto.SecretKey buildKey(String secret) {
        String effective = (secret == null || secret.isBlank())
                ? "ds-system-dev-secret-do-not-use-in-production"
                : secret;
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return Keys.hmacShaKeyFor(digest.digest(effective.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("JVM 缺少 SHA-256,无法构建 JWT 密钥", e);
        }
    }

    /**
     * 签发 JWT;expiresMinutes 为 null 时用配置默认值。
     * role 写入 claim(admin/user)——注意解析端并不以 claim 为权威(见 authenticate)。
     */
    public String createAccessToken(String userId, String username, UserRole role, Integer expiresMinutes) {
        int minutes = expiresMinutes == null ? settings.getJwtExpireMinutes() : expiresMinutes;
        Instant now = Instant.now();
        return Jwts.builder()
                .setSubject(userId)
                .claim("username", username)
                .claim("role", (role == null ? UserRole.USER : role).code())
                .setIssuedAt(Date.from(now))
                .setExpiration(Date.from(now.plus(minutes, ChronoUnit.MINUTES)))
                .signWith(key, SignatureAlgorithm.HS256)
                .compact();
    }

    /**
     * 解析并校验 JWT,回查用户后返回 UserContext。
     * 失败(过期/签名错/缺字段)或用户已删除时抛 TokenError(调用方转 401)。
     *
     * <p>角色以<b>用户表存储值</b>为权威(不读 claim):后台在用户管理页改角色后,
     * 该用户下一个请求即生效,不必等重新登录;claim 仅作冗余信息。
     */
    public UserContext authenticate(String token) throws TokenError {
        String userId;
        String username;
        try {
            Jws<Claims> claims = Jwts.parserBuilder()
                    .setSigningKey(key)
                    .build()
                    .parseClaimsJws(token);
            Claims body = claims.getBody();
            userId = body.getSubject();
            username = body.get("username", String.class);
        } catch (JwtException e) {
            throw new TokenError("无效的登录凭证:" + e.getMessage());
        }
        if (userId == null || userId.isBlank() || username == null || username.isBlank()) {
            throw new TokenError("token 缺少用户标识");
        }
        // token 有效但用户可能已被删除——回查一次,保证上下文与真实用户一致
        User user = userStore.getUserById(userId);
        if (user == null) {
            throw new TokenError("用户不存在或已被删除,请重新登录");
        }
        // 角色与会员等级都以用户表存储值为权威(不读 claim):后台改角色/会员等级后,
        // 该用户下一个请求即生效,不必等重新登录;claim 仅作冗余信息。
        return new UserContext(user.getUserId(), user.getUsername(), user.getEmail(), user.getPhone(),
                user.getRole(), user.getVipLevel());
    }
}
