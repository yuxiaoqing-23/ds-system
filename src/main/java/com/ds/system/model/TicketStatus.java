package com.ds.system.model;

/** 工单状态(对齐 Python 版 TicketStatus)。 */
public enum TicketStatus {

    WAITING("等待接入"),
    IN_SERVICE("服务中"),
    CLOSED("已关闭");

    public final String value;

    TicketStatus(String value) {
        this.value = value;
    }
}
