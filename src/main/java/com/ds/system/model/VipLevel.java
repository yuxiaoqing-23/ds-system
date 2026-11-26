package com.ds.system.model;

import com.fasterxml.jackson.annotation.JsonValue;

/**
 * 会员等级(VIP):普通用户 / 黄金会员 / 钻石会员 / 黑金会员。
 *
 * <p>与 {@link UserRole}(权限角色:user/admin)是<b>两个独立维度</b>:
 * 角色决定「能不能进管理页 / 能不能调退货工具」,会员等级决定
 * 「退货生成的售后单是否需要人工审核」。管理员也可以是普通用户会员。
 *
 * <p>退货自动审核规则({@link #autoApproveReturn}):
 * 仅普通用户生成「待审核」售后单,其余三档会员提交时直接置为
 * 「审核通过」(跳过人工审核环节,由 ReturnTools 在落库时决定初始状态)。
 *
 * <p>对外编码({@link #code})用英文小写,与 UserRole.code 风格一致:
 * JWT / REST 请求体 / 前端下拉 value 三处统一;{@link #label} 是中文展示名。
 * Hibernate 以 {@code @Enumerated(EnumType.STRING)} 存枚举名(NORMAL/GOLD/...),
 * 与 code 无关;解析时 code / 中文 / 枚举名三种都接受,便于前端和脚本调用。
 */
public enum VipLevel {

    NORMAL("normal", "普通用户"),
    GOLD("gold", "黄金会员"),
    DIAMOND("diamond", "钻石会员"),
    BLACK("black", "黑金会员");

    private final String code;
    private final String label;

    VipLevel(String code, String label) {
        this.code = code;
        this.label = label;
    }

    /** 机器可读编码(JSON 序列化 / JWT / 前端下拉 value)。 */
    @JsonValue
    public String code() {
        return code;
    }

    /** 中文展示名(用户管理表格 / 顶栏徽标)。 */
    public String label() {
        return label;
    }

    /** 该等级退货是否自动审核通过(普通用户走「待审核」)。 */
    public boolean autoApproveReturn() {
        return this != NORMAL;
    }

    /** 按 code / 中文 label / 枚举名解析(大小写不敏感);null 或非法返回 null。 */
    public static VipLevel of(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String wanted = value.trim();
        for (VipLevel v : values()) {
            if (v.code.equalsIgnoreCase(wanted)
                    || v.label.equals(wanted)
                    || v.name().equalsIgnoreCase(wanted)) {
                return v;
            }
        }
        return null;
    }

    /** 可选值文案(错误提示用):normal=普通用户 / gold=黄金会员 / ... */
    public static String options() {
        StringBuilder sb = new StringBuilder();
        for (VipLevel v : values()) {
            if (sb.length() > 0) {
                sb.append(" / ");
            }
            sb.append(v.code).append("=").append(v.label);
        }
        return sb.toString();
    }
}
