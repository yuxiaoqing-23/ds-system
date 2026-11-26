package com.ds.system.core;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * 密码哈希工具(PBKDF2-HMAC-SHA256),与 Python 版 app.core.security 格式完全一致:
 * {@code pbkdf2_sha256$iterations$salt_b64$hash_b64},迭代 120000 次。
 *
 * <p>种子数据(alice/bob,密码 123456)的哈希与登录校验共用同一实现。
 */
public final class PasswordHasher {

    private static final String ALGO = "pbkdf2_sha256";
    private static final int ITERATIONS = 120_000;
    private static final int SALT_BYTES = 16;
    private static final int KEY_BITS = 256;
    private static final SecureRandom RANDOM = new SecureRandom();

    private PasswordHasher() {
    }

    /** 生成随机盐并返回哈希字符串。 */
    public static String hashPassword(String password) throws GeneralSecurityException {
        byte[] salt = new byte[SALT_BYTES];
        RANDOM.nextBytes(salt);
        return hashPassword(password, salt);
    }

    /** 指定盐的哈希(种子数据可复现;测试用)。 */
    public static String hashPassword(String password, byte[] salt) throws GeneralSecurityException {
        byte[] dk = pbkdf2(password, salt, ITERATIONS);
        Base64.Encoder encoder = Base64.getEncoder();
        return String.format("%s$%d$%s$%s", ALGO, ITERATIONS,
                encoder.encodeToString(salt), encoder.encodeToString(dk));
    }

    /** 校验明文密码与存储哈希是否匹配;格式异常一律返回 false(与 Python 版一致)。 */
    public static boolean verifyPassword(String password, String stored) {
        try {
            String[] parts = stored.split("\\$");
            if (parts.length != 4 || !ALGO.equals(parts[0])) {
                return false;
            }
            int iterations = Integer.parseInt(parts[1]);
            byte[] salt = Base64.getDecoder().decode(parts[2]);
            byte[] expected = Base64.getDecoder().decode(parts[3]);
            byte[] actual = pbkdf2(password, salt, iterations);
            return MessageDigest.isEqual(expected, actual);
        } catch (Exception e) {
            return false;
        }
    }

    private static byte[] pbkdf2(String password, byte[] salt, int iterations)
            throws GeneralSecurityException {
        // PBKDF2WithHmacSHA256 是 JCA 标准名,无需第三方依赖
        javax.crypto.SecretKeyFactory factory =
                javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
        return factory.generateSecret(
                new javax.crypto.spec.PBEKeySpec(
                        password.toCharArray(), salt, iterations, KEY_BITS)).getEncoded();
    }
}
