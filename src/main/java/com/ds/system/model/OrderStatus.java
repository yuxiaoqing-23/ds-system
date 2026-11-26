package com.ds.system.model;

/**
 * 订单状态枚举(值即展示文案,前端/工具输出直接用 value)。
 *
 * <p>待付款 → 待发货 → 已发货 → 运输中 → 派送中 → 待收货 → 已签收,
 * 外加退货流程产生的「退货中」。注意"已签收"与"待收货"是两个状态:
 * 已签收=物流侧显示签收;待收货=买家尚未在平台确认收货。
 */
public enum OrderStatus {

    PENDING_PAYMENT("待付款"),
    PENDING_SHIPMENT("待发货"),
    SHIPPED("已发货"),
    IN_TRANSIT("运输中"),
    OUT_FOR_DELIVERY("派送中"),
    AWAITING_RECEIPT("待收货"),
    DELIVERED("已签收"),
    RETURNING("退货中");

    public final String value;

    OrderStatus(String value) {
        this.value = value;
    }

    /**
     * 按中文值解析;非法值抛 IllegalArgumentException(防止脏数据静默通过)。
     */
    public static OrderStatus of(String value) {
        for (OrderStatus s : values()) {
            if (s.value.equals(value)) {
                return s;
            }
        }
        throw new IllegalArgumentException("无效的订单状态: " + value
                + "(可选: " + options() + ")");
    }

    /** 可选值文案(错误提示用):待付款 / 待发货 / ... */
    public static String options() {
        StringBuilder sb = new StringBuilder();
        for (OrderStatus s : values()) {
            if (sb.length() > 0) {
                sb.append(" / ");
            }
            sb.append(s.value);
        }
        return sb.toString();
    }
}
