package com.ds.system.data;

import com.ds.system.model.User;
import com.ds.system.model.UserRole;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

/**
 * 用户 JPA 仓储(2026-11-05 由内存 Map 迁入,支撑重启后 /resume 现签 JWT)。
 *
 * <p>派生查询覆盖 UserStore 全部门面需求:
 * 登录按用户名查、用户管理列表按 ID 排序、删除前的管理员计数、
 * 新建用户的下一个 ID(max+1)。用户名唯一性在实体层加 DB 唯一约束
 * (username unique),应用层 existsUsername 做前置校验给出可读 400。
 */
@Repository
public interface UserRepository extends JpaRepository<User, String> {

    User findByUsername(String username);

    boolean existsByUsername(String username);

    long countByRole(UserRole role);

    /** 全部用户,按 user_id 升序(字符串序;演示 ID 等长数字,序即数序)。 */
    List<User> findAllByOrderByUserIdAsc();

    /** 全部用户 ID(下一个 ID 的 max+1 生成用)。 */
    @Query("select u.userId from User u")
    List<String> findAllUserIds();
}
