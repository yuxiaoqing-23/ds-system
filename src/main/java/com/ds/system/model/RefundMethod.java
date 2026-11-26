package com.ds.system.model;

/**
 * 退款方式(系统提示词 Step 5 的选项),对齐 Python 版 RefundMethod:
 * {@link #of} 做常见说法归一化。
 */
public enum RefundMethod {

    ORIGINAL("原路退回"),
    BALANCE("退回平台余额");

    public final String value;

    RefundMethod(String value) {
        this.value = value;
    }

    /** 按文案/常见说法归一化;无法识别返回 null。 */
    public static RefundMethod of(String value) {
        if (value == null) {
            return null;
        }
        String text = value.trim();
        String normalized = switch (text) {
            case "原路退回", "原路退款", "原路返回" -> "原路退回";
            case "退回平台余额", "退到余额", "平台余额", "余额" -> "退回平台余额";
            default -> text;
        };
        for (RefundMethod m : values()) {
            if (m.value.equals(normalized)) {
                return m;
            }
        }
        return null;
    }

    /** 可选值文案(错误提示用)。 */
    public static String options() {
        StringBuilder sb = new StringBuilder();
        for (RefundMethod m : values()) {
            if (sb.length() > 0) {
                sb.append(" / ");
            }
            sb.append(m.value);
        }
        return sb.toString();
    }
}
