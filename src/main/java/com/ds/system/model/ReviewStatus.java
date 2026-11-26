package com.ds.system.model;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

/**
 * 高价退货人工审核待办的状态机。
 *
 * <p>生命周期(异步人工审核方案,2026-10-21 起):
 * <pre>
 *   PENDING ──管理员点通过──▶ APPROVED ──┐
 *      │                                ├─▶(resume 跑完,result_text 落库,终态)
 *      ├──管理员点拒绝──▶ REJECTED ──────┤
 *      │                                │
 *      └──30 分钟无人处理(定时扫描)──▶ TIMEOUT ──┘
 * </pre>
 *
 * <p>只有 PENDING 可被决策/超时领取(原子转换,防管理员点击与定时扫描竞态);
 * resume 调用失败时由控制器把待办改回 PENDING 重试(自愈),不新增终态。
 *
 * <p>JSON 序列化走中文 value(与 OrderStatus/ReturnStatus 的展示约定一致,
 * 前端零转换);反序列化按中文值解析。
 */
public enum ReviewStatus {

    PENDING("待审核"),
    APPROVED("已通过"),
    REJECTED("已拒绝"),
    TIMEOUT("已超时");

    public final String value;

    ReviewStatus(String value) {
        this.value = value;
    }

    /** 中文展示值(Jackson 序列化走这里,前端零转换)。 */
    @JsonValue
    public String value() {
        return value;
    }

    /** 按中文值反序列化(非法值返回 null)。 */
    @JsonCreator
    public static ReviewStatus fromValue(String value) {
        return of(value);
    }

    /** 按中文值解析;非法值返回 null。 */
    public static ReviewStatus of(String value) {
        if (value == null) {
            return null;
        }
        String text = value.trim();
        for (ReviewStatus s : values()) {
            if (s.value.equals(text)) {
                return s;
            }
        }
        return null;
    }
}
