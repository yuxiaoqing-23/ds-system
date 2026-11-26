package com.ds.system.routers;

import com.ds.system.auth.CurrentUser;
import com.ds.system.auth.RequireAdmin;
import com.ds.system.core.Desensitize;
import com.ds.system.data.OrderStore;
import com.ds.system.data.UserStore;
import com.ds.system.model.User;
import com.ds.system.model.UserContext;
import com.ds.system.model.UserRole;
import com.ds.system.model.VipLevel;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * 用户管理路由(仅管理员,类级 {@link RequireAdmin}):用户增删改查 + 角色管理。
 *
 * <p>角色体系(2026-10-20 引入):
 * <ul>
 *   <li>ADMIN(管理员):页面全部功能 + 智能体全部工具;</li>
 *   <li>USER(普通用户):页面只读 + 智能体仅查询类工具
 *       (工具清单由 ds-system 的 MCP 工具清单过滤器按角色裁剪)。</li>
 * </ul>
 *
 * <p>接口(与订单/售后单管理同风格,错误一律 {"detail": ...}):
 * <ul>
 *   <li>GET    /api/users        用户列表(角色/会员等级/联系方式/注册时间);</li>
 *   <li>GET    /api/users/{id}   单个用户;</li>
 *   <li>POST   /api/users        新建用户(用户名唯一,角色默认普通用户);</li>
 *   <li>PUT    /api/users/{id}   更新(用户名不可改;密码留空则不修改);</li>
 *   <li>DELETE /api/users/{id}   删除(有订单 / 是最后一个管理员 / 是本人 → 400)。</li>
 * </ul>
 *
 * <p>脱敏约定(与登录/me 一致):email/phone 一律脱敏后返回,原始值不进响应;
 * 编辑时传新值即整体替换(看不到原值也不影响改)。
 */
@RequireAdmin
@RestController
@RequestMapping("/api/users")
public class UserController {

    private static final Logger log = LoggerFactory.getLogger(UserController.class);

    private final UserStore userStore;
    private final OrderStore orderStore;

    public UserController(UserStore userStore, OrderStore orderStore) {
        this.userStore = userStore;
        this.orderStore = orderStore;
    }

    // ---------- 出/入参模型 ----------

    /** 用户信息(脱敏后的联系方式 + 角色编码与中文名 + VIP 等级)。 */
    public static class UserOut {
        public String userId;
        public String username;
        public String role;
        public String roleLabel;
        /** 会员等级编码(normal/gold/diamond/black)与中文展示名。 */
        public String vipLevel;
        public String vipLabel;
        public String email;
        public String phone;
        public java.time.Instant createdAt;

        public UserOut(User user) {
            this.userId = user.getUserId();
            this.username = user.getUsername();
            this.role = user.getRole().code();
            this.roleLabel = user.getRole().label();
            this.vipLevel = user.getVipLevel().code();
            this.vipLabel = user.getVipLevel().label();
            this.email = maskEmail(user.getEmail());
            this.phone = maskPhone(user.getPhone());
            this.createdAt = user.getCreatedAt();
        }
    }

    public static class UserPage {
        public final int total;
        public final List<UserOut> items;

        public UserPage(List<User> users) {
            this.items = new ArrayList<>();
            for (User u : users) {
                items.add(new UserOut(u));
            }
            this.total = items.size();
        }
    }

    /** 新建用户入参;role 缺省普通用户。 */
    public static class UserCreate {
        @NotBlank(message = "用户名不能为空")
        @Size(max = 64, message = "用户名过长(最多 64 字符)")
        private String username;
        @NotBlank(message = "密码不能为空")
        @Size(min = 6, max = 64, message = "密码长度需在 6~64 位之间")
        private String password;
        @Size(max = 128, message = "邮箱过长")
        private String email;
        @Size(max = 32, message = "手机号过长")
        private String phone;
        /** admin / user;null 或空 → 普通用户。 */
        private String role;
        /** 会员等级 normal / gold / diamond / black;null 或空 → 普通用户。 */
        private String vip;

        public UserCreate() {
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

        public String getRole() {
            return role;
        }

        public void setRole(String role) {
            this.role = role;
        }

        public String getVip() {
            return vip;
        }

        public void setVip(String vip) {
            this.vip = vip;
        }
    }

    /** 更新用户入参:用户名不可改;密码留空不修改;其余字段传了才改。 */
    public static class UserUpdate {
        @Size(min = 6, max = 64, message = "密码长度需在 6~64 位之间")
        private String password;
        @Size(max = 128, message = "邮箱过长")
        private String email;
        @Size(max = 32, message = "手机号过长")
        private String phone;
        /** admin / user;传了才改(且受"最后一个管理员不可降级"约束)。 */
        private String role;
        /** 会员等级 normal / gold / diamond / black;传了才改。 */
        private String vip;

        public UserUpdate() {
        }

        public String getPassword() {
            return password;
        }

        public void setPassword(String password) {
            this.password = password;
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

        public String getRole() {
            return role;
        }

        public void setRole(String role) {
            this.role = role;
        }

        public String getVip() {
            return vip;
        }

        public void setVip(String vip) {
            this.vip = vip;
        }
    }

    // ---------- 接口 ----------

    @GetMapping
    public UserPage listUsers() {
        return new UserPage(userStore.allUsers());
    }

    @GetMapping("/{userId}")
    public UserOut getUser(@PathVariable("userId") String userId) {
        User user = userStore.getUserById(userId);
        if (user == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "用户不存在: " + userId);
        }
        return new UserOut(user);
    }

    @PostMapping
    public UserOut createUser(@Valid @RequestBody UserCreate req) {
        UserRole role = parseRole(req.getRole(), UserRole.USER);
        VipLevel vip = parseVip(req.getVip(), VipLevel.NORMAL);
        User user = userStore.create(req.getUsername(), req.getPassword(),
                req.getEmail(), req.getPhone(), role, vip);
        log.info("[用户管理] 新建用户 | user_id={} | username={} | role={} | vip={}",
                user.getUserId(), user.getUsername(), role.code(), vip.code());
        return new UserOut(user);
    }

    @PutMapping("/{userId}")
    public UserOut updateUser(@PathVariable("userId") String userId,
                              @Valid @RequestBody UserUpdate req,
                              @CurrentUser UserContext current) {
        if (req.getPassword() == null && req.getEmail() == null
                && req.getPhone() == null && req.getRole() == null && req.getVip() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "没有需要更新的字段(可选: password / email / phone / role / vip)");
        }
        User target = userStore.getUserById(userId);
        if (target == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "用户不存在: " + userId);
        }
        UserRole role = req.getRole() == null ? null : parseRole(req.getRole(), null);
        VipLevel vip = req.getVip() == null ? null : parseVip(req.getVip(), null);
        if (role == UserRole.USER && target.getRole() == UserRole.ADMIN && userStore.countAdmins() <= 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "系统至少需要保留一名管理员,不能降级最后一个管理员");
        }
        User user = userStore.update(userId, req.getPassword(), req.getEmail(), req.getPhone(),
                role, vip);
        log.info("[用户管理] 更新用户 | user_id={} | 改角色={} | 改会员={} | 改密码={} | 操作人={}",
                userId, role == null ? "否" : role.code(),
                vip == null ? "否" : vip.code(),
                req.getPassword() == null || req.getPassword().isBlank() ? "否" : "是", current.getUserId());
        return new UserOut(user);
    }

    @DeleteMapping("/{userId}")
    public Map<String, Object> deleteUser(@PathVariable("userId") String userId,
                                          @CurrentUser UserContext current) {
        User target = userStore.getUserById(userId);
        if (target == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "用户不存在: " + userId);
        }
        // 校验顺序:存在 → 有订单 → 最后一个管理员 → 本人。
        // 「最后管理员」必须早于「本人」:能删最后一个管理员的只可能是其本人
        // (其他管理员已不存在),放后面这条保护就永远打不到,提示也会退化成
        // "不能删除当前登录用户"(不如"至少保留一名管理员"可操作)。
        if (orderStore.hasOrders(userId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "该用户名下还有订单,不能删除(可先改普通用户角色限制其权限)");
        }
        if (target.getRole() == UserRole.ADMIN && userStore.countAdmins() <= 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "系统至少需要保留一名管理员,不能删除最后一个管理员");
        }
        if (userId.equals(current.getUserId())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不能删除当前登录用户");
        }
        userStore.delete(userId);
        log.info("[用户管理] 删除用户 | user_id={} | username={} | 操作人={}",
                userId, target.getUsername(), current.getUserId());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("detail", "用户已删除: " + target.getUsername() + "(" + userId + ")");
        return out;
    }

    // ---------- 内部 ----------

    /** 解析会员等级;非法值 400 并提示可选值(defaultValue 仅在入参缺省时使用)。 */
    private static VipLevel parseVip(String value, VipLevel defaultValue) {
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        VipLevel vip = VipLevel.of(value);
        if (vip == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "无效的会员等级: " + value + "(可选: " + VipLevel.options() + ")");
        }
        return vip;
    }

    /** 解析角色编码;非法值 400 并提示可选值(defaultValue 仅在入参缺省时使用)。 */
    private static UserRole parseRole(String value, UserRole defaultValue) {
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        UserRole role = UserRole.ofCode(value);
        if (role == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "无效的角色: " + value + "(可选: user=普通用户 / admin=管理员)");
        }
        return role;
    }

    private static String maskEmail(String value) {
        return value == null || value.isBlank() ? "" : Desensitize.maskEmail(value);
    }

    private static String maskPhone(String value) {
        return value == null || value.isBlank() ? "" : Desensitize.maskPhone(value);
    }
}
