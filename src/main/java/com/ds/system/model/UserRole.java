package com.ds.system.model;

import com.fasterxml.jackson.annotation.JsonValue;

/**
 * 用户角色:USER(普通用户)/ ADMIN(管理员)。
 *
 * <p>权限模型(等级制,满足即可):
 * <ul>
 *   <li>ADMIN:系统全部功能——页面增删改(订单/售后/用户管理)+
 *       智能体全部工具(含退货流程的 check_return_rules /
 *       submit_return_application);</li>
 *   <li>USER:页面只读(可查看订单/售后/审计,不能改);
 *       智能体仅查询类工具——查订单/物流、天气、发货方式、转人工。</li>
 * </ul>
 *
 * <p>声明顺序即权限等级(USER=0 &lt; ADMIN=1),{@link #allows} 按等级比较。
 *
 * <p>对外编码({@link #code})全小写 admin/user——JWT claim、REST 响应、
 * 透传 ls-quickstart 请求体三处统一,避免大小写/中文混用;
 * {@link #label} 是中文展示名,前端徽标/下拉直接用。
 */
public enum UserRole {

    USER("user", "普通用户"),
    ADMIN("admin", "管理员");

    private final String code;
    private final String label;

    UserRole(String code, String label) {
        this.code = code;
        this.label = label;
    }

    /** 机器可读编码(JSON / JWT / 跨服务透传都用它;Jackson 序列化也走这里)。 */
    @JsonValue
    public String code() {
        return code;
    }

    /** 中文展示名。 */
    public String label() {
        return label;
    }

    /** 当前角色是否满足 required 要求(ADMIN 满足一切,USER 只满足 USER 级)。 */
    public boolean allows(UserRole required) {
        return required == null || this.ordinal() >= required.ordinal();
    }

    /** 按编码解析(大小写不敏感;也接受枚举名 ADMIN/USER);null/非法返回 null。 */
    public static UserRole ofCode(String code) {
        if (code == null || code.isBlank()) {
            return null;
        }
        String wanted = code.trim();
        for (UserRole r : values()) {
            if (r.code.equalsIgnoreCase(wanted) || r.name().equalsIgnoreCase(wanted)) {
                return r;
            }
        }
        return null;
    }
}
