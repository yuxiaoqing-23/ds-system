package com.ds.system.model;

/**
 * 退货原因(2026-11-10 长期记忆改造:四值改为
 * 七天无理由 / 质量问题 / 发错货 / 尺码不合适)。
 *
 * <p>与系统提示词 Step 3、MCP 工具参数描述、ls-quickstart
 * {@code app.memo.profile.RETURN_REASONS} 逐字一致 —— 长期记忆的
 * ``_stats`` key / ``default_reason`` / 回显值只允许用这 4 个标准值。
 *
 * <p>{@link #of} 做常见说法归一化(用户不会按标准词说话);旧枚举值
 * 「不喜欢(无理由)」归到七天无理由、「破损」归到质量问题。
 */
public enum ReturnReason {

    NO_REASON("七天无理由"),
    QUALITY("质量问题"),
    WRONG_ITEM("发错货"),
    WRONG_SIZE("尺码不合适");

    public final String value;

    ReturnReason(String value) {
        this.value = value;
    }

    /** 按文案/常见说法归一化;无法识别返回 null(调用方提示可选值)。 */
    public static ReturnReason of(String value) {
        if (value == null) {
            return null;
        }
        String text = value.trim();
        String normalized = switch (text) {
            case "无理由", "不喜欢", "不想要", "不想要了", "七天无理由",
                 "7天无理由", "7 天无理由", "不喜欢(无理由)" -> "七天无理由";
            case "质量", "品质", "质量问题", "破损", "损坏", "坏了" -> "质量问题";
            case "发错", "发错货", "错发", "寄错了", "发错了" -> "发错货";
            case "尺码不对", "码数不对", "尺寸不对", "大小不合适", "不合身",
                 "尺码不合适" -> "尺码不合适";
            default -> text;
        };
        for (ReturnReason r : values()) {
            if (r.value.equals(normalized)) {
                return r;
            }
        }
        return null;
    }

    /** 可选值文案(错误提示用)。 */
    public static String options() {
        StringBuilder sb = new StringBuilder();
        for (ReturnReason r : values()) {
            if (sb.length() > 0) {
                sb.append(" / ");
            }
            sb.append(r.value);
        }
        return sb.toString();
    }
}
