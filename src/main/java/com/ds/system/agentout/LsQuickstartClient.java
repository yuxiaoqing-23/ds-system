package com.ds.system.agentout;

import com.ds.system.config.AppSettings;
import com.ds.system.model.UserContext;
import com.ds.system.web.TraceIdFilter;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * ls-quickstart 智能体出口层客户端(JDK 11+ java.net.http.HttpClient,零第三方依赖)。
 *
 * <p>拆分后 ds-system 不再直连大模型:智能体循环(模型↔工具往返)在 ls-quickstart
 * 的 app/out 内完成,本类负责把对话请求代理过去:
 * <ul>
 *   <li>{@link #chat} 非流式(POST /api/out/agent/chat → {reply, session_id});</li>
 *   <li>{@link #chatFull} 非流式(带 interrupt 载荷:高价退货人工审核挂起);</li>
 *   <li>{@link #chatStream} SSE 流式(POST /api/out/agent/chat/stream,
 *       逐行读 data: 事件,分发 delta / error / interrupt,[DONE] 结束);</li>
 *   <li>{@link #resume} 人工审核恢复(POST /api/out/agent/resume,
 *       管理员通过/拒绝或超时兜底后把决策喂回图里)。</li>
 * </ul>
 *
 * <p>请求头(两类令牌职责分离):
 * <ul>
 *   <li>X-Agent-Service-Token:服务间共享密钥(两边 .env 同值,防内网乱调);</li>
 *   <li>X-Ds-User-Token:ds-system 签发的用户 JWT 原文——ls-quickstart 不验签,
 *       只在回调 ds-system 工具执行/审计写入时原样带上,归属校验由此保留。</li>
 * </ul>
 *
 * <p>流式实现要点:BodyHandlers.ofInputStream() 拿到响应体输入流后逐行读、
 * 逐行分发(不缓冲整段),保证打字机效果;读超时放宽到
 * settings.agent_service_timeout_seconds(智能体循环可能数分钟)。
 *
 * <p>错误映射:连接失败/超时/非 2xx 一律转成中文可读消息,由 AgentController
 * 以 SSE error 事件或 5xx 返回给前端,绝不把堆栈抛给用户。
 */
@Component
public class LsQuickstartClient {

    private static final Logger log = LoggerFactory.getLogger(LsQuickstartClient.class);

    private final AppSettings settings;
    private final com.fasterxml.jackson.databind.ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public LsQuickstartClient(AppSettings settings,
                              com.fasterxml.jackson.databind.ObjectMapper objectMapper) {
        this.settings = settings;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();
    }

    /** 下游(ls-quickstart)不可用/出错的统一运行时异常,message 已是可读中文。 */
    public static class AgentServiceException extends RuntimeException {
        public AgentServiceException(String message) {
            super(message);
        }

        public AgentServiceException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    // ------------------------------------------------------------------
    // 非流式
    // ------------------------------------------------------------------

    /**
     * 非流式对话,返回 AI 回复全文。
     *
     * @param message   用户消息
     * @param sessionId 会话标识(透传给 ls-quickstart 做记忆隔离)
     * @param user      当前登录用户(user_id/user_name 供系统提示词使用)
     * @param userToken 用户 JWT 原文(Authorization 头里的 Bearer 值)
     */
    public String chat(String message, String sessionId, UserContext user, String userToken,
                      String traceId) {
        return chatFull(message, sessionId, user, userToken, traceId).reply;
    }

    /** 非流式对话结果(带 interrupt 载荷,高价退货人工审核用)。 */
    public static class ChatOutcome {
        public final String reply;
        /** 非空 = 本轮触发人工审核、图已暂停、申请未提交(待办载荷)。 */
        public final com.fasterxml.jackson.databind.JsonNode interrupt;

        public ChatOutcome(String reply, com.fasterxml.jackson.databind.JsonNode interrupt) {
            this.reply = reply;
            this.interrupt = interrupt;
        }
    }

    /**
     * 非流式对话(带 interrupt 载荷):高价退货人工审核挂起时,ls-quickstart
     * 不跑完而是把 interrupt 状态与载荷塞进响应,本项目据此落待办。
     */
    public ChatOutcome chatFull(String message, String sessionId, UserContext user,
                                String userToken, String traceId) {
        HttpRequest request = buildRequest("/api/out/agent/chat",
                requestBody(message, sessionId, user), userToken, traceId);
        try {
            HttpResponse<String> resp = httpClient.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() != 200) {
                throw new AgentServiceException(errorMessage(resp.statusCode(), resp.body()));
            }
            JsonNode root = objectMapper.readTree(resp.body());
            JsonNode interrupt = root.has("interrupt") && !root.path("interrupt").isNull()
                    ? root.path("interrupt") : null;
            return new ChatOutcome(root.path("reply").asText(""), interrupt);
        } catch (HttpConnectTimeoutException e) {
            throw new AgentServiceException("智能体服务连接超时,请稍后重试", e);
        } catch (ConnectException e) {
            throw new AgentServiceException(unreachableMessage(), e);
        } catch (HttpTimeoutException e) {
            throw new AgentServiceException("智能体服务响应超时,请稍后重试", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AgentServiceException("对话被中断,请重试", e);
        } catch (IOException e) {
            throw new AgentServiceException("智能体服务响应解析失败: " + e.getMessage(), e);
        }
    }

    // ------------------------------------------------------------------
    // 人工审核恢复(/resume)
    // ------------------------------------------------------------------

    /**
     * 恢复高价退货人工审核并跑完本轮(POST /api/out/agent/resume)。
     *
     * @param applicant   申请人(顾客)上下文——resume 会真实执行
     *                     submit_return_application,MCP 工具回调需要她的 JWT 做归属校验
     * @param sessionId   会话标识(与触发审核那次对话同值)
     * @param decisionType approve=通过 / reject=拒绝 / timeout=超时兜底
     * @param remark      审核意见(拒绝时展示给顾客;timeout 时忽略,ls 自行合成话术)
     * @param userToken   为申请人**新签**的用户 JWT(管理员浏览器里没有顾客令牌,
     *                     由控制器按用户表现签;JWT 解析以用户表为权威,重签安全)
     * @return 响应 {status, reply, interrupt}(status=done/interrupted/no_pending)
     */
    public JsonNode resume(UserContext applicant, String sessionId, String decisionType,
                           String remark, String userToken, String traceId) {
        Map<String, Object> decision = new LinkedHashMap<>();
        decision.put("type", decisionType);
        if (remark != null && !remark.isBlank()) {
            decision.put("message", remark);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        Map<String, Object> userNode = new LinkedHashMap<>();
        userNode.put("user_id", applicant.getUserId());
        userNode.put("user_name", applicant.getUserName());
        userNode.put("role", applicant.getRole().code());
        body.put("user", userNode);
        body.put("session_id", sessionId);
        body.put("decision", decision);
        HttpRequest request;
        try {
            request = buildRequest("/api/out/agent/resume",
                    objectMapper.writeValueAsString(body), userToken, traceId);
        } catch (IOException e) {
            throw new AgentServiceException("恢复请求序列化失败: " + e.getMessage(), e);
        }
        try {
            HttpResponse<String> resp = httpClient.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() != 200) {
                throw new AgentServiceException(errorMessage(resp.statusCode(), resp.body()));
            }
            return objectMapper.readTree(resp.body());
        } catch (HttpConnectTimeoutException e) {
            throw new AgentServiceException("智能体服务连接超时,请稍后重试", e);
        } catch (ConnectException e) {
            throw new AgentServiceException(unreachableMessage(), e);
        } catch (HttpTimeoutException e) {
            throw new AgentServiceException("智能体服务响应超时,请稍后重试", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AgentServiceException("恢复被中断,请重试", e);
        } catch (IOException e) {
            throw new AgentServiceException("智能体服务响应解析失败: " + e.getMessage(), e);
        }
    }

    // ------------------------------------------------------------------
    // SSE 流式
    // ------------------------------------------------------------------

    /**
     * SSE 流式对话:逐行读 ls-quickstart 的事件流并分发。
     *
     * @param onDelta 收到文本增量的回调(调用方负责转发前端)
     * @param onError 对话出错(已尽力吐出的增量仍有效)的回调
     */
    public void chatStream(String message, String sessionId, UserContext user, String userToken,
                           String traceId, Consumer<String> onDelta, Consumer<Exception> onError) {
        chatStream(message, sessionId, user, userToken, traceId, onDelta, onError,
                interrupt -> { }, () -> { });
    }

    /**
     * SSE 流式对话(带 interrupt 分发):高价退货人工审核挂起时,ls-quickstart
     * 发一条 {"interrupt": 载荷} 事件后结束流(本次对话请求到此为止,
     * 恢复走 /resume)。调用方(AgentController)负责落待办并转发前端。
     *
     * @param onInterrupt 收到人工审核挂起载荷的回调
     */
    public void chatStream(String message, String sessionId, UserContext user, String userToken,
                           String traceId, Consumer<String> onDelta, Consumer<Exception> onError,
                           Consumer<JsonNode> onInterrupt) {
        chatStream(message, sessionId, user, userToken, traceId, onDelta, onError,
                onInterrupt, () -> { });
    }

    /**
     * SSE 流式对话(带 interrupt + reset 分发)。
     *
     * <p>reset:ls-quickstart 每开启一个新的模型流就发一条 {"reset": true},
     * 表示前一段增量是中间过程(转交寒暄 / 子 Agent 输出),前端应清空已累积
     * 文本,只保留最后一个流 = Supervisor 面向用户的最终回复,避免"回复打印两遍"。
     *
     * @param onReset 收到流切换标记的回调(调用方转发前端)
     */
    public void chatStream(String message, String sessionId, UserContext user, String userToken,
                           String traceId, Consumer<String> onDelta, Consumer<Exception> onError,
                           Consumer<JsonNode> onInterrupt, Runnable onReset) {
        HttpRequest request = buildRequest("/api/out/agent/chat/stream",
                requestBody(message, sessionId, user), userToken, traceId);
        try {
            HttpResponse<InputStream> resp = httpClient.send(request,
                    HttpResponse.BodyHandlers.ofInputStream());
            if (resp.statusCode() != 200) {
                String body = readAll(resp.body());
                onError.accept(new AgentServiceException(errorMessage(resp.statusCode(), body)));
                return;
            }
            // 逐行读 SSE:data: {...}\n\n 一条一行;[DONE] 结束
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(resp.body(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (!line.startsWith("data:")) {
                        continue;
                    }
                    String payload = line.substring("data:".length()).trim();
                    if (payload.isEmpty()) { 
                        
                        continue;
                    }
                    if ("[DONE]".equals(payload)) {
                        break;
                    }
                    JsonNode event = objectMapper.readTree(payload);
                    if (event.has("reset")) {
                        onReset.run();
                    } else if (event.has("delta")) {
                        onDelta.accept(event.path("delta").asText(""));
                    } else if (event.has("interrupt")) {
                        // 人工审核挂起:载荷带给调用方落待办;流随后结束
                        onInterrupt.accept(event.path("interrupt"));
                    } else if (event.has("error")) {
                        onError.accept(new AgentServiceException(
                                event.path("error").asText("智能体对话出错")));
                    }
                }
            }
        } catch (HttpConnectTimeoutException e) {
            onError.accept(new AgentServiceException("智能体服务连接超时,请稍后重试", e));
        } catch (ConnectException e) {
            onError.accept(new AgentServiceException(unreachableMessage(), e));
        } catch (HttpTimeoutException e) {
            onError.accept(new AgentServiceException("智能体服务响应超时,请稍后重试", e));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            onError.accept(new AgentServiceException("对话被中断,请重试", e));
        } catch (IOException e) {
            // 客户端提前断开也会落到这里:已吐出的增量有效,按错误事件收尾即可
            log.debug("[智能体代理] 流式读取结束(客户端可能已断开): {}", e.toString());
        }
    }

    // ------------------------------------------------------------------
    // 长期记忆(2026-11-10):ds-system 管理页 / 售后单终态事件代理
    // ------------------------------------------------------------------

    /** 批量列出已有画像(管理页再用 UserStore.allUsers() 左连接补「未配置」)。 */
    public JsonNode listAllMemos() {
        return jsonRequest("GET", "/api/out/agent/memo/all", null);
    }

    /**
     * 售后单终态事件回调:写 _stats / 升格 / 降格。
     * 只认「审核通过」,由 MemoEventPublisher 异步调用;失败只告警。
     */
    public JsonNode recordReturnEvent(String userId, String applicationNo,
                                      String reason, String status) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("user_id", userId);
        body.put("application_no", applicationNo);
        body.put("reason", reason);
        body.put("status", status);
        return jsonRequest("POST", "/api/out/agent/memo/return-event", toJson(body));
    }

    /** 管理页纠错:改 home_city / default_reason 或 clear 清空整条。 */
    public JsonNode fixMemo(String userId, Map<String, Object> fields) {
        String path = "/api/out/agent/memo/" + encodePath(userId);
        return jsonRequest("PUT", path, toJson(fields));
    }

    /** 非对话类 JSON 请求:短超时(5s),非 2xx / 网络异常统一转中文异常。 */
    private JsonNode jsonRequest(String method, String path, String body) {
        HttpRequest request = buildRequest(method, path, body, null, null, 5L);
        try {
            HttpResponse<String> resp = httpClient.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                throw new AgentServiceException(errorMessage(resp.statusCode(), resp.body()));
            }
            return objectMapper.readTree(resp.body());
        } catch (AgentServiceException e) {
            throw e;
        } catch (HttpConnectTimeoutException | ConnectException e) {
            throw new AgentServiceException("长期记忆服务不可达(" 
                    + settings.getAgentServiceBaseUrl() + ")", e);
        } catch (HttpTimeoutException e) {
            throw new AgentServiceException("长期记忆服务响应超时", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AgentServiceException("长期记忆请求被中断", e);
        } catch (IOException e) {
            throw new AgentServiceException("长期记忆服务响应解析失败: " + e.getMessage(), e);
        }
    }

    private String toJson(Map<String, Object> body) {
        try {
            return objectMapper.writeValueAsString(body);
        } catch (IOException e) {
            throw new AgentServiceException("长期记忆请求序列化失败: " + e.getMessage(), e);
        }
    }

    /** 路径段编码(用户 ID 只含字母数字,仍做兜底防空格被编成 +)。 */
    private static String encodePath(String value) {
        return java.net.URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    // ------------------------------------------------------------------
    // 内部
    // ------------------------------------------------------------------

    private String requestBody(String message, String sessionId, UserContext user) {
        try {
            // snake_case 契约:{message, session_id, user:{user_id, user_name, role}}
            // role(admin/user)供 ls-quickstart 选系统提示词变体(动态提示词):
            // 管理员全功能;普通用户只有查询类工具与转人工。
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("message", message);
            body.put("session_id", sessionId);
            Map<String, Object> userNode = new LinkedHashMap<>();
            userNode.put("user_id", user.getUserId());
            userNode.put("user_name", user.getUserName());
            userNode.put("role", user.getRole().code());
            body.put("user", userNode);
            return objectMapper.writeValueAsString(body);
        } catch (IOException e) {
            throw new AgentServiceException("对话请求序列化失败: " + e.getMessage(), e);
        }
    }

    private HttpRequest buildRequest(String path, String body, String userToken, String traceId) {
        // 对话类请求可能跑数分钟的智能体循环,沿用配置的长超时
        return buildRequest("POST", path, body, userToken, traceId,
                (long) settings.getAgentServiceTimeoutSeconds());
    }

    /** 通用请求构造(对话 POST / 记忆 GET·POST·PUT);记忆接口走短超时。 */
    private HttpRequest buildRequest(String method, String path, String body,
                                     String userToken, String traceId, long timeoutSeconds) {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(settings.getAgentServiceBaseUrl() + path))
                .timeout(Duration.ofSeconds(timeoutSeconds))
                .header("Content-Type", "application/json")
                .header("X-Agent-Service-Token", settings.getAgentServiceToken());
        if (userToken != null && !userToken.isBlank()) {
            builder.header("X-Ds-User-Token", userToken);
        }
        // 链路追踪:透传 traceId 给 ls-quickstart(供 LangSmith metadata 关联 + /mcp 工具回调带回)
        if (traceId != null && !traceId.isBlank()) {
            builder.header(TraceIdFilter.TRACE_HEADER, traceId);
        }
        HttpRequest.BodyPublisher publisher = body == null
                ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8);
        switch (method) {
            case "GET" -> builder.GET();
            case "PUT" -> builder.PUT(publisher);
            case "DELETE" -> builder.method("DELETE", publisher);
            default -> builder.POST(publisher);
        }
        return builder.build();
    }

    private String errorMessage(int status, String body) {
        String detail = body;
        try {
            JsonNode root = objectMapper.readTree(body == null ? "{}" : body);
            if (root.has("detail")) {
                detail = root.path("detail").asText(body);
            }
        } catch (IOException ignored) {
            // 响应体不是 JSON,原样透出(截断防超长)
        }
        if (detail != null && detail.length() > 300) {
            detail = detail.substring(0, 300) + "...";
        }
        return "智能体服务返回异常(HTTP " + status + "): " + (detail == null || detail.isBlank() ? "无详情" : detail);
    }

    private String unreachableMessage() {
        return "智能体服务不可达(" + settings.getAgentServiceBaseUrl()
                + "),请确认 ls-quickstart 已启动";
    }

    private static String readAll(InputStream in) throws IOException {
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(in, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line);
            }
            return sb.toString();
        }
    }
}
