package com.ds.system.data;

import com.ds.system.core.PasswordHasher;
import com.ds.system.model.User;
import com.ds.system.model.UserRole;
import com.ds.system.model.VipLevel;
import jakarta.annotation.PostConstruct;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * 用户数据存储(2026-11-05 起由 JPA 仓储支撑,替代原内存 Map)。
 *
 * <p>demo 数据:alice(1000)/ bob(2000)/ joke(3000),密码均为 123456(pbkdf2
 * 哈希,与 Python 版 app.data.users 一致);alice/bob 为<b>管理员</b>
 * (角色体系引入后种子账号保持全功能),joke 为普通用户(供权限回归)。
 * 库为空时播种(@PostConstruct + 各入口的 seed() 守卫)。
 *
 * <p>用户管理( routers.UserController )用的写操作都收敛在本类:
 * 用户名唯一性、ID 自增(种子 1000/2000,新建从 2001 起)、删除前由
 * 调用方配合 OrderStore.hasOrders 阻断(有订单的用户删了会造出孤儿订单)。
 *
 * <p>公开 API 与内存版完全一致:UserController / OrderController /
 * AuthController / JwtService / ReviewResumeService 零改动。
 */
// 注意:用 @Component 而非 @Repository——本类是存储门面(带业务校验),
// @Repository 会被 Spring Data 的 PersistenceExceptionTranslationInterceptor 代理,
// 把业务异常(IllegalArgumentException/IllegalStateException)翻译成
// InvalidDataAccessApiUsageException,导致 GlobalExceptionHandler 的 400 规则失效→500。
@Component
public class UserStore {

    private final UserRepository repository;

    public UserStore(UserRepository repository) {
        this.repository = repository;
    }

    @PostConstruct
    public void seed() {
        if (repository.count() > 0) {
            return;
        }
        try {
            User alice = new User("1000", "alice", PasswordHasher.hashPassword("123456"),
                    "alice@example.com", "13812345678", Instant.now());
            alice.setRole(UserRole.ADMIN);
            repository.save(alice);
            User bob = new User("2000", "bob", PasswordHasher.hashPassword("123456"),
                    "bob@example.com", "13998765432", Instant.now());
            bob.setRole(UserRole.ADMIN);
            repository.save(bob);
            User joke = new User("3000", "joke", PasswordHasher.hashPassword("123456"),
                    "joke@example.com", "13998768891", Instant.now());
            joke.setRole(UserRole.USER);
            repository.save(joke);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("种子用户密码哈希失败", e);
        }
    }

    public User getUserById(String userId) {
        seed();
        return repository.findById(userId).orElse(null);
    }

    public User getUserByUsername(String username) {
        seed();
        return repository.findByUsername(username);
    }

    /** 全部用户,按 user_id 排序(编辑订单表单的"可选购买人"下拉 + 用户管理列表用)。 */
    public List<User> allUsers() {
        seed();
        return repository.findAllByOrderByUserIdAsc();
    }

    // ---------- 用户管理(CRUD) ----------

    /** 下一个用户 ID:现有最大数字 ID + 1(种子 1000/2000 → 新建从 2001 起)。 */
    public String nextUserId() {
        seed();
        long max = 2000;
        for (String id : repository.findAllUserIds()) {
            try {
                max = Math.max(max, Long.parseLong(id));
            } catch (NumberFormatException ignored) {
                // 非数字 ID 跳过(演示数据不会出现)
            }
        }
        return String.valueOf(max + 1);
    }

    /** 用户名是否已存在(大小写敏感,与登录查询一致)。 */
    public boolean existsUsername(String username) {
        seed();
        if (username == null) {
            return false;
        }
        return repository.existsByUsername(username.trim());
    }

    /** 管理员数量(删除/降级最后一个管理员前的阻断校验用)。 */
    public long countAdmins() {
        seed();
        return repository.countByRole(UserRole.ADMIN);
    }

    /**
     * 新建用户(用户管理);用户名重复 → IllegalArgumentException(控制器转 400)。
     * role 为 null 按普通用户处理。旧签名保留,会员等级按普通用户兜底。
     */
    public User create(String username, String rawPassword, String email, String phone,
                       UserRole role) {
        return create(username, rawPassword, email, phone, role, VipLevel.NORMAL);
    }

    /** 新建用户(带会员等级);vipLevel 为 null 按普通用户处理。 */
    public User create(String username, String rawPassword, String email, String phone,
                       UserRole role, VipLevel vipLevel) {
        seed();
        String name = username == null ? "" : username.trim();
        if (name.isEmpty()) {
            throw new IllegalArgumentException("用户名不能为空");
        }
        if (existsUsername(name)) {
            throw new IllegalArgumentException("用户名已存在: " + name);
        }
        String hash;
        try {
            hash = PasswordHasher.hashPassword(rawPassword);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("密码哈希失败", e);
        }
        User user = new User(nextUserId(), name, hash,
                email == null ? "" : email.trim(), phone == null ? "" : phone.trim(),
                Instant.now());
        user.setRole(role);
        user.setVipLevel(vipLevel);
        return repository.save(user);
    }

    public User update(String userId, String password, String email, String phone,
                       UserRole role) {
        return update(userId, password, email, phone, role, null);
    }

    /**
     * 更新用户资料(带会员等级);vipLevel 传 null 表示不改会员等级。
     * <b>用户名不可改</b>(订单/审计/JWT 都按 ID 归属,改名无收益只会添乱)。
     * password 为 null/空则不修改;email/phone/role 传 null 的字段不动。
     * 用户不存在 → {@link UserNotFoundException}(控制器转 404)。
     */
    public User update(String userId, String password, String email, String phone,
                       UserRole role, VipLevel vipLevel) {
        seed();
        Optional<User> found = repository.findById(userId);
        if (found.isEmpty()) {
            throw new UserNotFoundException(userId);
        }
        User user = found.get();
        if (password != null && !password.isBlank()) {
            try {
                user.setPasswordHash(PasswordHasher.hashPassword(password));
            } catch (GeneralSecurityException e) {
                throw new IllegalStateException("密码哈希失败", e);
            }
        }
        if (email != null) {
            user.setEmail(email.trim());
        }
        if (phone != null) {
            user.setPhone(phone.trim());
        }
        if (role != null) {
            user.setRole(role);
        }
        if (vipLevel != null) {
            user.setVipLevel(vipLevel);
        }
        return repository.save(user);
    }

    /** 删除用户;不存在 → {@link UserNotFoundException}(控制器转 404)。 */
    public void delete(String userId) {
        seed();
        if (!repository.existsById(userId)) {
            throw new UserNotFoundException(userId);
        }
        repository.deleteById(userId);
    }

    /** 用户不存在(数据层)→ 控制器转 404。 */
    public static class UserNotFoundException extends RuntimeException {
        public UserNotFoundException(String userId) {
            super("用户不存在: " + userId);
        }
    }
}
