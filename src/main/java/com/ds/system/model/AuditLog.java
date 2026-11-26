package com.ds.system.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.Basic;
import jakarta.persistence.Column;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/**
 * 审计日志数据模型(对齐 Python 版 AuditLog),已落库为 JPA 实体。
 *
 * <p>两类事件共用同一张表:模型调用(model) / 工具调用(tool),用 event_type 区分;
 * 带 status 与 error_message:工具或模型调用失败时也记录(status="failed")。
 *
 * <p>新增字段(本期):
 * <ul>
 *   <li>traceId:请求唯一链路标识(由 TraceIdFilter 生成或透传上游 X-Trace-Id),
 *       打通 ds-system → ls-quickstart → /mcp 工具回调 全链路,亦供 LangSmith 关联;</li>
 *   <li>latencyMs:本次调用耗时(毫秒),模型延迟由 ls-quickstart 回传、工具延迟由
 *       ToolAuditAspect 本地计量,供统计看板算 P99。</li>
 * </ul>
 */
@Entity
@Table(name = "audit_log", indexes = {
        @Index(name = "idx_audit_optime", columnList = "operation_time"),
        @Index(name = "idx_audit_user", columnList = "user_id"),
        @Index(name = "idx_audit_event", columnList = "event_type"),
        @Index(name = "idx_audit_status", columnList = "status"),
        @Index(name = "idx_audit_trace", columnList = "trace_id")
})
public class AuditLog {

    /** 主键(uuid hex,与 Python 版一致)。 */
    @Id
    private String id = UUID.randomUUID().toString().replace("-", "");

    private String userId;
    private String userName;

    @Enumerated(EnumType.STRING)
    private EventType eventType;

    @Enumerated(EnumType.STRING)
    private Status status;

    private Instant operationTime = Instant.now();
    private String threadId;

    /** 请求链路唯一标识(全链路追踪 + LangSmith 关联)。 */
    @Column(name = "trace_id", length = 64)
    private String traceId;

    /** 本次调用耗时(毫秒):模型延迟来自 ls-quickstart 回传,工具延迟本地计量。 */
    private Integer latencyMs;

    // ---- 失败态 ----
    private String errorMessage;

    // ---- 模型类字段(event_type=MODEL;失败时为空) ----
    @Lob
    private String modelInput;
    @Lob
    private String modelOutput;

    @Embedded
    private TokenUsage tokenUsage;

    // ---- 工具类字段(event_type=TOOL;失败时 tool_output 为空) ----
    private String toolName;
    @Lob
    private String toolInput;
    @Lob
    private String toolOutput;

    public AuditLog() {
    }

    /** 供列表/详情视图判断"是否失败"的便捷方法(不序列化)。 */
    @JsonIgnore
    public boolean isFailed() {
        return status == Status.FAILED;
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getUserId() {
        return userId;
    }

    public void setUserId(String userId) {
        this.userId = userId;
    }

    public String getUserName() {
        return userName;
    }

    public void setUserName(String userName) {
        this.userName = userName;
    }

    public EventType getEventType() {
        return eventType;
    }

    public void setEventType(EventType eventType) {
        this.eventType = eventType;
    }

    public Status getStatus() {
        return status;
    }

    public void setStatus(Status status) {
        this.status = status;
    }

    public Instant getOperationTime() {
        return operationTime;
    }

    public void setOperationTime(Instant operationTime) {
        this.operationTime = operationTime;
    }

    public String getThreadId() {
        return threadId;
    }

    public void setThreadId(String threadId) {
        this.threadId = threadId;
    }

    public String getErrorMessage() {
        return errorMessage;
    }

    public void setErrorMessage(String errorMessage) {
        this.errorMessage = errorMessage;
    }

    public String getModelInput() {
        return modelInput;
    }

    public void setModelInput(String modelInput) {
        this.modelInput = modelInput;
    }

    public String getModelOutput() {
        return modelOutput;
    }

    public void setModelOutput(String modelOutput) {
        this.modelOutput = modelOutput;
    }

    public TokenUsage getTokenUsage() {
        return tokenUsage;
    }

    public void setTokenUsage(TokenUsage tokenUsage) {
        this.tokenUsage = tokenUsage;
    }

    public String getToolName() {
        return toolName;
    }

    public void setToolName(String toolName) {
        this.toolName = toolName;
    }

    public String getToolInput() {
        return toolInput;
    }

    public void setToolInput(String toolInput) {
        this.toolInput = toolInput;
    }

    public String getToolOutput() {
        return toolOutput;
    }

    public void setToolOutput(String toolOutput) {
        this.toolOutput = toolOutput;
    }

    public String getTraceId() {
        return traceId;
    }

    public void setTraceId(String traceId) {
        this.traceId = traceId;
    }

    public Integer getLatencyMs() {
        return latencyMs;
    }

    public void setLatencyMs(Integer latencyMs) {
        this.latencyMs = latencyMs;
    }
}
