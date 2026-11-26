package com.ds.system.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * 系统用户(对齐 Python 版 User,对应需求 用户id|用户名|登录密码|邮箱|手机号,
 * 密码以哈希存储,不存明文)。
 *
 * <p>持久化(2026-11-05 supervisor 改造):由内存 Store 迁为 JPA 实体
 * (H2 文件库 ./data/dsdb,ddl-auto: update 自动建表),支撑"ds-system
 * 重启后用户不丢、不用重新登录"。用户名唯一约束由数据库保证
 * (UserStore 先 existsByUsername 预检兜底可读错误)。
 */
@Entity
@Table(name = "app_user")
public class User {

    @Id
    private String userId;

    @Column(unique = true, nullable = false, length = 64)
    private String username;
    /** pbkdf2_sha256$iterations$salt_b64$hash_b64(见 core.PasswordHasher)。 */
    @JsonIgnore
    private String passwordHash;
    private String email = "";
    private String phone = "";
    private Instant createdAt = Instant.now();
    /** 角色:普通用户(默认)/ 管理员;种子账号 alice/bob 为管理员(见 UserStore.seed)。 */
    @Enumerated(EnumType.STRING)
    @Column(length = 16, nullable = false)
    private UserRole role = UserRole.USER;
    /**
     * 会员等级(VIP,2026-11-10 新增):普通用户 / 黄金会员 / 钻石会员 / 黑金会员。
     * 与 role 独立:role 管权限,vipLevel 管「退货是否自动审核通过」。
     * 默认普通用户——ddl-auto=update 给已存在的用户行加列时值为 NULL,
     * 故 getter 做 null 兜底(见 getVipLevel),避免升级后老数据 NPE。
     */
    @Enumerated(EnumType.STRING)
    @Column(length = 16)
    private VipLevel vipLevel = VipLevel.NORMAL;

    public User() {
    }

    public User(String userId, String username, String passwordHash,
                String email, String phone, Instant createdAt) {
        this.userId = userId;
        this.username = username;
        this.passwordHash = passwordHash;
        this.email = email;
        this.phone = phone;
        this.createdAt = createdAt;
    }

    public String getUserId() {
        return userId;
    }

    public void setUserId(String userId) {
        this.userId = userId;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    @JsonIgnore
    public String getPasswordHash() {
        return passwordHash;
    }

    public void setPasswordHash(String passwordHash) {
        this.passwordHash = passwordHash;
    }

    public String getEmail() {
        return email;
    }

    public void setEmail(String email) {
        this.email = email;
    }

    public String getPhone() {
        return phone;
    }

    public void setPhone(String phone) {
        this.phone = phone;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }

    public UserRole getRole() {
        return role;
    }

    public void setRole(UserRole role) {
        this.role = role == null ? UserRole.USER : role;
    }

    /** 会员等级;老数据该列为 NULL 时按「普通用户」处理(升级兼容)。 */
    public VipLevel getVipLevel() {
        return vipLevel == null ? VipLevel.NORMAL : vipLevel;
    }

    public void setVipLevel(VipLevel vipLevel) {
        this.vipLevel = vipLevel == null ? VipLevel.NORMAL : vipLevel;
    }
}
