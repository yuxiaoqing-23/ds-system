package com.ds.system.model;

/** 审计状态(对齐 Python 版 Status):成功(success) / 失败(failed)。 */
public enum Status {

    SUCCESS("success"),
    FAILED("failed");

    public final String value;

    Status(String value) {
        this.value = value;
    }

    public static Status of(String value) {
        for (Status s : values()) {
            if (s.value.equals(value)) {
                return s;
            }
        }
        throw new IllegalArgumentException("无效的状态: " + value);
    }
}
