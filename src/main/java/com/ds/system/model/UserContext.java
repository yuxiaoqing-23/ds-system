package com.ds.system.model;

/**
 * Agent 运行时上下文,携带当前登录用户信息(对齐 Python 版 UserContext)。
 *
 * <p>工具通过该上下文拿到 user_id 做归属校验;由登录拦截器构造并随请求传递。
 */
public class UserContext {

    private final String userId;
    private final String userName;
    private final String email;
    private final String phone;
    private final UserRole role;
    /** 会员等级(退货自动审核判定用;由 JwtService 回查用户表填入,改等级即时生效)。 */
    private final VipLevel vipLevel;

    public UserContext(String userId, String userName, String email, String phone,
                       UserRole role, VipLevel vipLevel) {
        this.userId = userId;
        this.userName = userName;
        this.email = email == null ? "" : email;
        this.phone = phone == null ? "" : phone;
        this.role = role == null ? UserRole.USER : role;
        this.vipLevel = vipLevel == null ? VipLevel.NORMAL : vipLevel;
    }

    /** 五参构造(兼容旧调用方):会员等级按普通用户处理。 */
    public UserContext(String userId, String userName, String email, String phone, UserRole role) {
        this(userId, userName, email, phone, role, VipLevel.NORMAL);
    }

    /** 四参构造(兼容旧调用方):角色按普通用户、会员等级按普通用户处理。 */
    public UserContext(String userId, String userName, String email, String phone) {
        this(userId, userName, email, phone, UserRole.USER, VipLevel.NORMAL);
    }

    public String getUserId() {
        return userId;
    }

    public String getUserName() {
        return userName;
    }

    public String getEmail() {
        return email;
    }

    public String getPhone() {
        return phone;
    }

    /** 当前用户角色(JWT 解析时以用户表存储值为权威,改角色即时生效)。 */
    public UserRole getRole() {
        return role;
    }

    /** 是否管理员(页面门控 / @RequireAdmin / 工具权限判断共用)。 */
    public boolean isAdmin() {
        return role == UserRole.ADMIN;
    }

    /** 当前会员等级(以用户表为权威,后台改等级后下一次请求即生效)。 */
    public VipLevel getVipLevel() {
        return vipLevel;
    }

    /** 退货生成的售后单是否直接「审核通过」(普通用户走「待审核」)。 */
    public boolean autoApproveReturn() {
        return vipLevel.autoApproveReturn();
    }
}
