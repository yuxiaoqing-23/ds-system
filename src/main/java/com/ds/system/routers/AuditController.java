package com.ds.system.routers;

import com.ds.system.auth.CurrentUser;
import com.ds.system.data.AuditStore;
import com.ds.system.model.AuditLog;
import com.ds.system.model.EventType;
import com.ds.system.model.Status;
import com.ds.system.model.TokenUsage;
import com.ds.system.model.UserContext;
import jakarta.validation.Valid;
import java.util.ArrayList;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * 审计日志路由(需登录后才能查看),对齐 Python 版 app.routers.audit_router。
 *
 * <p>接口:
 * <ul>
 *   <li>GET /api/audit/logs           列表:用户名称|用户ID|类型|操作时间|是否失败,
 *       支持 user_id / tool_name 筛选 + 分页;</li>
 *   <li>GET /api/audit/logs/{log_id}  详情:按"类型 + 成败"展示输入输出、token 用量、
 *       工具名称、失败信息;</li>
 *   <li>POST /api/audit/logs           写入模型审计(event_type 固定 model,
 *       供 ls-quickstart 的模型审计中间件回调;user_id/user_name 以登录用户为准);</li>
 *   <li>GET /api/audit/tools          已出现过的工具名称列表(前端筛选下拉)。</li>
 * </ul>
 *
 * <p>详情展示规则(与 Python 版一致,由前端按字段有无决定渲染):
 * <ul>
 *   <li>模型调用 成功:模型输入 / 模型输出 / token 用量(输入/输出/合计);</li>
 *   <li>工具调用 成功:工具名称 / 工具输入 / 工具输出;</li>
 *   <li>模型调用 失败:token 用量(失败时通常为空,显示"—")/ 失败信息;</li>
 *   <li>工具调用 失败:工具名称 / 失败信息。</li>
 * </ul>
 *
 * <p>权限说明:演示项目所有登录用户均可查看全部审计记录(故提供 user_id 筛选);
 * 生产环境应按角色限制(如仅管理员可看全量)。
 */
@RestController
@RequestMapping("/api/audit")
public class AuditController {

    private final AuditStore auditStore;

    public AuditController(AuditStore auditStore) {
        this.auditStore = auditStore;
    }

    /** 列表行:用户名称 | 用户ID | 类型 | 操作时间 | 是否失败。 */
    public static class AuditLogItem {
        public String id;
        public String userId;
        public String userName;
        public String eventType;
        public java.time.Instant operationTime;
        public String status;
        public String toolName;
        public String traceId;
    }

    public static class TokenUsageOut {
        public Integer promptTokens;
        public Integer completionTokens;
        public Integer totalTokens;
    }

    /** 详情:按类型/成败由前端决定展示哪些字段(规则见类 docstring)。 */
    public static class AuditLogDetail {
        public String id;
        public String userId;
        public String userName;
        public String eventType;
        public String status;
        public java.time.Instant operationTime;
        public String threadId;
        // 链路追踪
        public String traceId;
        public Integer latencyMs;
        // 工具类
        public String toolName;
        public String toolInput;
        public String toolOutput;
        // 模型类
        public String modelInput;
        public String modelOutput;
        public TokenUsageOut tokenUsage;
        // 失败态
        public String errorMessage;
    }

    public static class AuditLogPage {
        public final int total;
        public final int page;
        public final int pageSize;
        public final List<AuditLogItem> items;

        public AuditLogPage(int total, int page, int pageSize, List<AuditLogItem> items) {
            this.total = total;
            this.page = page;
            this.pageSize = pageSize;
            this.items = items;
        }
    }

    /**
     * 模型审计写入入参(供 ls-quickstart out 出口层 POST,方案 B)。
     *
     * <p>user_id / user_name / event_type 不接收:分别以登录用户(JWT)为准、
     * 固定为 model——防止调用方伪造他人审计;tool 事件由 MCP 工具调用
     * (ToolAuditAspect 拦截 @McpTool)执行时原地落库,不走此接口。
     */
    public static class AuditLogRequest {
        private String threadId;
        private String status = "success";
        private String modelInput;
        private String modelOutput;
        private TokenUsage tokenUsage;
        private String errorMessage;
        /** 链路追踪标识(由 ls-quickstart 透传,与 ds-system 生成的 traceId 一致)。 */
        private String traceId;
        /** 模型调用耗时(毫秒),由 ls-quickstart 计量后回传。 */
        private Integer latencyMs;

        public AuditLogRequest() {
        }

        public String getThreadId() {
            return threadId;
        }

        public void setThreadId(String threadId) {
            this.threadId = threadId;
        }

        public String getStatus() {
            return status;
        }

        public void setStatus(String status) {
            this.status = status;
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

        public String getErrorMessage() {
            return errorMessage;
        }

        public void setErrorMessage(String errorMessage) {
            this.errorMessage = errorMessage;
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

    /**
     * 写入模型审计(event_type 固定 model;user_id/user_name 以登录用户为准)。
     * 供 ls-quickstart 的模型审计中间件回调;写库失败由全局异常处理转 5xx,
     * ls-quickstart 侧只告警不中断对话。
     */
    @PostMapping("/logs")
    public AuditLogDetail createLog(@Valid @RequestBody AuditLogRequest req,
                                    @CurrentUser UserContext current) {
        Status status;
        try {
            status = Status.of(req.getStatus() == null || req.getStatus().isBlank() ? "success" : req.getStatus());
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "status 仅支持 success / failed");
        }
        AuditLog record = new AuditLog();
        record.setUserId(current.getUserId());
        record.setUserName(current.getUserName());
        record.setEventType(EventType.MODEL);
        record.setStatus(status);
        record.setThreadId(req.getThreadId());
        record.setModelInput(req.getModelInput());
        record.setModelOutput(req.getModelOutput());
        record.setTokenUsage(req.getTokenUsage());
        record.setErrorMessage(req.getErrorMessage());
        record.setTraceId(req.getTraceId());
        record.setLatencyMs(req.getLatencyMs());
        auditStore.write(record);
        return toDetail(record);
    }

    @GetMapping("/logs")
    public AuditLogPage listLogs(
            @RequestParam(value = "user_id", required = false) String userId,
            @RequestParam(value = "tool_name", required = false) String toolName,
            @RequestParam(value = "trace_id", required = false) String traceId,
            @RequestParam(value = "page", defaultValue = "1") int page,
            @RequestParam(value = "page_size", defaultValue = "10") int pageSize,
            @CurrentUser UserContext current) {
        // 分页参数防御性钳制(对齐 Python 版 ge=1 / le=100)
        if (page < 1) {
            page = 1;
        }
        if (pageSize < 1) {
            pageSize = 1;
        }
        if (pageSize > 100) {
            pageSize = 100;
        }

        // 多维过滤(用户ID / 工具名 / traceId)后按时间倒序(详见 AuditStore.filter)
        List<AuditLog> logs = auditStore.filter(userId, toolName, traceId);
        logs.sort(java.util.Comparator.comparing(AuditLog::getOperationTime).reversed());
        int total = logs.size();
        int start = (page - 1) * pageSize;
        List<AuditLogItem> items = new ArrayList<>();
        for (int i = start; i < Math.min(start + pageSize, total); i++) {
            items.add(toItem(logs.get(i)));
        }
        return new AuditLogPage(total, page, pageSize, items);
    }

    @GetMapping("/logs/{logId}")
    public AuditLogDetail getLog(@PathVariable("logId") String logId,
                                 @CurrentUser UserContext current) {
        AuditLog record = auditStore.getById(logId);
        if (record == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "审计日志不存在");
        }
        return toDetail(record);
    }

    @GetMapping("/tools")
    public java.util.Map<String, List<String>> listTools(@CurrentUser UserContext current) {
        return java.util.Map.of("tools", auditStore.distinctToolNames());
    }

    // ---------- 内部转换 ----------

    private static AuditLogItem toItem(AuditLog r) {
        AuditLogItem item = new AuditLogItem();
        item.id = r.getId();
        item.userId = r.getUserId();
        item.userName = r.getUserName();
        item.eventType = r.getEventType().value;
        item.operationTime = r.getOperationTime();
        item.status = r.getStatus().value;
        item.toolName = r.getToolName();
        item.traceId = r.getTraceId();
        return item;
    }

    private static AuditLogDetail toDetail(AuditLog r) {
        AuditLogDetail detail = new AuditLogDetail();
        detail.id = r.getId();
        detail.userId = r.getUserId();
        detail.userName = r.getUserName();
        detail.eventType = r.getEventType().value;
        detail.status = r.getStatus().value;
        detail.operationTime = r.getOperationTime();
        detail.threadId = r.getThreadId();
        detail.traceId = r.getTraceId();
        detail.latencyMs = r.getLatencyMs();
        detail.toolName = r.getToolName();
        detail.toolInput = r.getToolInput();
        detail.toolOutput = r.getToolOutput();
        detail.modelInput = r.getModelInput();
        detail.modelOutput = r.getModelOutput();
        TokenUsage tu = r.getTokenUsage();
        if (tu != null) {
            TokenUsageOut out = new TokenUsageOut();
            out.promptTokens = tu.getPromptTokens();
            out.completionTokens = tu.getCompletionTokens();
            out.totalTokens = tu.getTotalTokens();
            detail.tokenUsage = out;
        }
        detail.errorMessage = r.getErrorMessage();
        return detail;
    }
}
