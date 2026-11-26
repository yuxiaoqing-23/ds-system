package com.ds.system.model;

/** 审计事件类型(对齐 Python 版 EventType):模型调用(model) / 工具调用(tool)。 */
public enum EventType {

    MODEL("model"),
    TOOL("tool");

    public final String value;

    EventType(String value) {
        this.value = value;
    }

    public static EventType of(String value) {
        for (EventType t : values()) {
            if (t.value.equals(value)) {
                return t;
            }
        }
        throw new IllegalArgumentException("无效的事件类型: " + value);
    }
}
