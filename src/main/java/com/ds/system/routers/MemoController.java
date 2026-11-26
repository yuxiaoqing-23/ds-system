package com.ds.system.routers;

import com.ds.system.agentout.LsQuickstartClient;
import com.ds.system.auth.CurrentUser;
import com.ds.system.auth.RequireAdmin;
import com.ds.system.core.JsonUtils;
import com.ds.system.data.AuditStore;
import com.ds.system.data.UserStore;
import com.ds.system.model.AuditLog;
import com.ds.system.model.EventType;
import com.ds.system.model.ReturnReason;
import com.ds.system.model.Status;
import com.ds.system.model.User;
import com.ds.system.model.UserContext;
import com.ds.system.tools.WeatherTool;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * 长期记忆管理接口(2026-10-15 新增,仅管理员)。
 *
 * <p>**ds-system 不落主本**:记忆存于 ls-quickstart 的 SQLite KV Store,
 * 本控制器只做两件事:
 * <ol>
 *   <li>GET  /api/memos —— 调 FastAPI {@code GET /memo/all} 拿已有画像,
 *       再用 {@link UserStore#allUsers()} 左连接补出「未配置」用户(页面要能
 *       看到全部用户,而不只是聊过天的人);</li>
 *   <li>PUT  /api/memos/{userId} —— 页面纠错/清空转发 FastAPI
 *       {@code PUT /memo/{user_id}},并落一条工具审计日志
 *       (tool_name=memo_fix,含操作人、目标用户、提交字段、成败)。</li>
 * </ol>
 *
 * <p>售后单「审核通过」事件不经此控制器:由 {@code MemoEventPublisher}
 * 在 ReturnStore 落库后异步 fire-and-forget 直接回调 FastAPI,与本页解耦。
 *
 * <p>下游(ls-quickstart)未启动 / 返回 4xx·5xx 时统一转 502 + 中文原因,
 * 不把堆栈泄给页面;GlobalExceptionHandler 会包装成 {@code {"detail": ...}}。
 */
@RequireAdmin
@RestController
@RequestMapping("/api/memos")
public class MemoController {

    private static final Logger log = LoggerFactory.getLogger(MemoController.class);

    private static final String TOOL_NAME = "memo_fix";

    private final LsQuickstartClient client;
    private final UserStore userStore;
    private final AuditStore auditStore;

    public MemoController(LsQuickstartClient client, UserStore userStore, AuditStore auditStore) {
        this.client = client;
        this.userStore = userStore;
        this.auditStore = auditStore;
    }

    /** 全部用户 + 其记忆画像(未配置的用户 profile=null)。 */
    @GetMapping
    public Map<String, Object> list() {
        JsonNode remote;
        try {
            remote = client.listAllMemos();
        } catch (LsQuickstartClient.AgentServiceException e) {
            throw downstream(e);
        }

        // user_id → (profile, version);Python 侧已 normalize,页面只读展示
        Map<String, JsonNode> profiles = new LinkedHashMap<>();
        Map<String, Integer> versions = new LinkedHashMap<>();
        for (JsonNode item : remote.path("items")) {
            String uid = item.path("user_id").asText("");
            if (uid.isEmpty()) {
                continue;
            }
            profiles.put(uid, item.get("profile"));
            versions.put(uid, item.path("version").asInt(0));
        }

        // 左连接:以 ds-system 用户表为主(含未配置用户)
        List<Map<String, Object>> items = new ArrayList<>();
        for (User u : userStore.allUsers()) {
            items.add(row(u.getUserId(), u.getUsername(), profiles, versions, true));
        }
        // Python 侧残留的孤儿画像(用户已被删除/外部脚本写入)也列出来,便于清理
        for (String uid : profiles.keySet()) {
            boolean known = items.stream().anyMatch(r -> uid.equals(r.get("user_id")));
            if (!known) {
                items.add(row(uid, "(用户不存在)", profiles, versions, false));
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", items);
        out.put("total", items.size());
        // 纠错弹层的下拉选项由后端给:城市与 WeatherTool 假数据表同源,
        // 原因与 ReturnReason 枚举同源,避免前端再硬编码一份。
        out.put("city_options", WeatherTool.cities());
        out.put("reason_options", Arrays.stream(ReturnReason.values())
                .map(r -> r.value).toList());
        return out;
    }

    private static Map<String, Object> row(String userId, String username,
                                           Map<String, JsonNode> profiles,
                                           Map<String, Integer> versions,
                                           boolean knownUser) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("user_id", userId);
        row.put("username", username);
        row.put("known_user", knownUser);
        row.put("configured", profiles.containsKey(userId));
        row.put("profile", profiles.get(userId));  // null = 未配置
        row.put("version", versions.getOrDefault(userId, 0));
        return row;
    }

    /**
     * 页面纠错 / 清空:只接受 home_city / default_reason / clear 三项,
     * 其余观察区字段一律只读(Python 侧 MemoFixRequest 亦不接收)。
     * 字段用 Map 接收,既能兼容 snake_case,也能区分「没传」与「传空串清空」。
     */
    @PutMapping("/{userId}")
    public Map<String, Object> fix(@PathVariable("userId") String userId,
                                   @RequestBody Map<String, Object> body,
                                   @CurrentUser UserContext current) {
        String uid = userId == null ? "" : userId.trim();
        if (uid.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "user_id 不能为空");
        }
        Map<String, Object> fields = new LinkedHashMap<>();
        if (body.containsKey("home_city") || body.containsKey("homeCity")) {
            fields.put("home_city", text(body.containsKey("home_city")
                    ? body.get("home_city") : body.get("homeCity")));
        }
        if (body.containsKey("default_reason") || body.containsKey("defaultReason")) {
            fields.put("default_reason", text(body.containsKey("default_reason")
                    ? body.get("default_reason") : body.get("defaultReason")));
        }
        boolean clear = Boolean.TRUE.equals(body.get("clear"));
        if (clear) {
            fields.put("clear", true);
        }
        if (!clear && fields.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "没有需要更新的字段(可选: home_city / default_reason / clear)");
        }

        ObjectNode input = JsonUtils.obj();
        input.put("target_user_id", uid);
        fields.forEach((k, v) -> input.put(k, String.valueOf(v)));
        String inputJson = JsonUtils.dump(input);

        JsonNode result;
        try {
            result = client.fixMemo(uid, fields);
        } catch (LsQuickstartClient.AgentServiceException e) {
            audit(current, inputJson, Status.FAILED, null, e.getMessage());
            log.warn("[长期记忆] 纠错失败 | 目标用户={} | 操作人={} | 错误={}",
                    uid, current.getUserId(), e.toString());
            throw downstream(e);
        }
        audit(current, inputJson, Status.SUCCESS, result.toString(), null);
        log.info("[长期记忆] 纠错已转发 | 目标用户={} | 字段={} | 清空={} | 操作人={}",
                uid, fields.keySet(), clear, current.getUserId());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("user_id", uid);
        out.put("cleared", result.path("cleared").asBoolean(false));
        out.put("written", result.path("written").asBoolean(true));
        out.put("profile", result.get("profile"));
        return out;
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    /** 审计写库失败只告警,不影响纠错主流程(与 ToolAuditAspect 同原则)。 */
    private void audit(UserContext operator, String inputJson, Status status,
                       String output, String error) {
        try {
            AuditLog record = new AuditLog();
            record.setUserId(operator.getUserId());
            record.setUserName(operator.getUserName());
            record.setEventType(EventType.TOOL);
            record.setStatus(status);
            record.setToolName(TOOL_NAME);
            record.setToolInput(inputJson);
            record.setToolOutput(output);
            record.setErrorMessage(error);
            record.setTraceId(MDC.get("traceId"));
            auditStore.write(record);
        } catch (Exception e) {
            log.warn("[审计] 长期记忆纠错审计写库失败(不影响主流程): {}", e.toString());
        }
    }

    private static ResponseStatusException downstream(LsQuickstartClient.AgentServiceException e) {
        return new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                "长期记忆服务不可用: " + e.getMessage());
    }
}
