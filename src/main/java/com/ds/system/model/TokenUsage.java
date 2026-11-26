package com.ds.system.model;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;

/**
 * Token 用量(对齐 Python 版 TokenUsage):输入 / 输出 / 合计。
 * 失败时通常为空(前端显示 "—")。作为 {@link AuditLog} 的嵌入对象持久化。
 */
@Embeddable
public class TokenUsage {

    private Integer promptTokens;
    private Integer completionTokens;
    private Integer totalTokens;

    public TokenUsage() {
    }

    public TokenUsage(Integer promptTokens, Integer completionTokens, Integer totalTokens) {
        this.promptTokens = promptTokens;
        this.completionTokens = completionTokens;
        this.totalTokens = totalTokens;
    }

    public Integer getPromptTokens() {
        return promptTokens;
    }

    public void setPromptTokens(Integer promptTokens) {
        this.promptTokens = promptTokens;
    }

    public Integer getCompletionTokens() {
        return completionTokens;
    }

    public void setCompletionTokens(Integer completionTokens) {
        this.completionTokens = completionTokens;
    }

    public Integer getTotalTokens() {
        return totalTokens;
    }

    public void setTotalTokens(Integer totalTokens) {
        this.totalTokens = totalTokens;
    }
}
