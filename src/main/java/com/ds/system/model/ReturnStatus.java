package com.ds.system.model;

/**
 * 售后单状态(2026-11-10 长期记忆改造:去掉「已退款」,审核通过即为终态)。
 *
 * <p>状态机:待审核 → 审核通过(终态);待审核 → 已拒绝(终态)。
 * 终态到达后不允许再改(见 {@code ReturnStore.updateReturnStatus})。
 *
 * <p>VIP 自动审核:黄金/钻石/黑金会员提交退货时初始状态直接是「审核通过」
 * (终态),因此长期记忆的退货事件回调在建单时就要触发一次。
 *
 * <p>hasPending 的「占用态」含 待审核 / 审核通过:审核通过虽已是终态,
 * 但同一商品行已退过货,仍要防重复提交(语义上是"已占用"而非"进行中")。
 */
public enum ReturnStatus {

    PENDING_REVIEW("待审核"),
    APPROVED("审核通过"),
    REJECTED("已拒绝");

    public final String value;

    ReturnStatus(String value) {
        this.value = value;
    }

    /** 按中文值解析;非法值返回 null(调用方提示可选值)。 */
    public static ReturnStatus of(String value) {
        if (value == null) {
            return null;
        }
        String text = value.trim();
        for (ReturnStatus s : values()) {
            if (s.value.equals(text)) {
                return s;
            }
        }
        return null;
    }

    /** 可选值文案(错误提示用)。 */
    public static String options() {
        StringBuilder sb = new StringBuilder();
        for (ReturnStatus s : values()) {
            if (sb.length() > 0) {
                sb.append(" / ");
            }
            sb.append(s.value);
        }
        return sb.toString();
    }
}
