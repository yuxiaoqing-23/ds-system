package com.ds.system.routers;

import com.ds.system.agentout.LsQuickstartClient;
import com.ds.system.agentout.LsQuickstartClient.AgentServiceException;
import com.ds.system.agentout.ReviewResumeService;
import com.ds.system.auth.CurrentUser;
import com.ds.system.model.ReviewNotification;
import com.ds.system.model.UserContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/**
 * 智能体路由(需登录):对话请求代理到 ls-quickstart 的 app/out 出口层。
 *
 * <p>拆分后 ds-system 不再直连大模型:POST /api/agent/chat(非流式)+
 * POST /api/agent/chat/stream(SSE 流式)均由 {@link LsQuickstartClient}
 * 转发到 ls-quickstart;工具经 MCP 协议发现和调用——ls-quickstart 作为
 * MCP Client 拉取并调用本项目 POST /mcp 端点上的 {@link
 * com.ds.system.mcp.DsMcpTools} 注解工具(模型↔工具往返整个闭环)。
 *
 * <p>本类职责(纯转发 + 人工审核待办落地,不碰业务):
 * <ul>
 *   <li>从 Authorization 头取出用户 JWT 原文,经 X-Ds-User-Token 透传
 *       (令牌已过拦截器校验,可信);</li>
 *   <li>SSE 事件原样转发:reset / delta / error / interrupt,[DONE]
 *       (interrupt 为 2026-10-21 新增件,reset 为 2026-11-05 流级去重新增件);</li>
 *   <li>高价退货人工审核(异步):收到 interrupt 即落待办
 *       ({@link ReviewResumeService#registerInterrupt},按订单幂等)并把
 *       事件(附待办单号)转发前端——本次对话请求到此结束,恢复由管理员在
 *       /api/review-notifications 处理后调 ls-quickstart /resume 完成;</li>
 *   <li>下游错误(连接失败/超时/非 2xx)映射为中文可读消息。</li>
 * </ul>
 *
 * <p>session_id 由前端生成并持久化,同一用户同一会话共享记忆
 * (记忆存于 ls-quickstart 的 SQLite checkpointer,thread_id = user_id:session_id)。
 *
 * <p>SSE 事件格式(每行一条,UTF-8):
 * <pre>
 *   data: {"reset": "1"}\n\n          —— 新的模型流开始,前端清空已累积文本(只保留最终回复)
 *   data: {"delta": "文本增量"}\n\n   —— 正常增量,可有多条
 *   data: {"error": "错误信息"}\n\n   —— 执行出错(已尽力吐出的增量仍有效)
 *   data: {"interrupt": {...}}\n\n   —— 高价退货人工审核挂起(含 notification_id),
 *                                       之后流结束;顾客端渲染"审核中"并轮询 mine
 *   data: [DONE]\n\n                  —— 流结束,固定最后一条
 * </pre>
 */
@RestController
@RequestMapping("/api/agent")
public class AgentController {

    private static final Logger log = LoggerFactory.getLogger(AgentController.class);

    private final LsQuickstartClient agentClient;
    private final ReviewResumeService reviewService;
    private final ObjectMapper objectMapper;

    public AgentController(LsQuickstartClient agentClient, ReviewResumeService reviewService,
                           ObjectMapper objectMapper) {
        this.agentClient = agentClient;
        this.reviewService = reviewService;
        this.objectMapper = objectMapper;
    }

    /** 聊天入参(契约不变)。 */
    public static class ChatRequest {
        @NotBlank(message = "消息不能为空")
        @Size(max = 4000, message = "消息过长(最多 4000 字)")
        private String message;
        @Size(max = 64, message = "session_id 过长(最多 64 字符)")
        private String sessionId = "default";

        public ChatRequest() {
        }

        public String getMessage() {
            return message;
        }

        public void setMessage(String message) {
            this.message = message;
        }

        public String getSessionId() {
            return sessionId;
        }

        public void setSessionId(String sessionId) {
            this.sessionId = sessionId;
        }
    }

    /** 聊天响应(契约不变;interrupt 为 2026-10-21 新增的可选字段)。 */
    public static class ChatResponse {
        public final String reply;
        public final String sessionId;
        /** 高价退货人工审核挂起载荷(非空 = 待审核,申请未提交)。 */
        public final Object interrupt;

        public ChatResponse(String reply, String sessionId, Object interrupt) {
            this.reply = reply;
            this.sessionId = sessionId;
            this.interrupt = interrupt;
        }

        public String getReply() {
            return reply;
        }

        public String getSessionId() {
            return sessionId;
        }

        public Object getInterrupt() {
            return interrupt;
        }
    }

    @PostMapping("/chat")
    public ChatResponse chat(@Valid @RequestBody ChatRequest req,
                             @CurrentUser UserContext user,
                             @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false)
                             String authorization) {
        try {
            LsQuickstartClient.ChatOutcome outcome = agentClient.chatFull(
                    req.getMessage(), req.getSessionId(), user, bearerToken(authorization),
                    currentTraceId());
            Object interrupt = registerInterrupt(outcome.interrupt, req.getSessionId());
            if (interrupt != null) {
                return new ChatResponse(REVIEW_WAITING_TEXT, req.getSessionId(), interrupt);
            }
            return new ChatResponse(outcome.reply, req.getSessionId(), null);
        } catch (AgentServiceException e) {
            log.warn("[智能体] 非流式对话失败 | user_id={} | 错误={}", user.getUserId(), e.getMessage());
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage());
        }
    }

    /**
     * 与智能体对话(SSE 流式,需登录)。
     *
     * <p>StreamingResponseBody 在 MVC 异步线程池(mvcTaskExecutor)中执行,
     * 不占用 Tomcat 工作线程;下游智能体循环是阻塞式,正好适配。
     * 响应头对齐拆分前(防 Nginx 反代缓冲,打字机效果变批量)。
     */
    @PostMapping(value = "/chat/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<StreamingResponseBody> stream(
            @Valid @RequestBody ChatRequest req,
            @CurrentUser UserContext user,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        HttpHeaders headers = new HttpHeaders();
        headers.setCacheControl(CacheControl.noCache());
        headers.add("Connection", "keep-alive");
        headers.add("X-Accel-Buffering", "no");

        // 在请求线程(非异步线程)捕获 traceId,供下方异步 lambda 透传给 ls-quickstart
        final String traceId = currentTraceId();

        StreamingResponseBody body = outputStream -> {
            try {
                agentClient.chatStream(req.getMessage(), req.getSessionId(), user,
                        bearerToken(authorization), traceId,
                        delta -> {
                            try {
                                send(outputStream, "delta", delta);
                            } catch (IOException e) {
                                throw new AgentServiceException(
                                        "SSE 写出失败(客户端可能已断开): " + e.getMessage(), e);
                            }
                        },
                        error -> {
                            try {
                                send(outputStream, "error", error.getMessage());
                            } catch (IOException ignored) {
                                // 客户端已断开,无需再写
                            }
                        },
                        interrupt -> {
                            // 高价退货人工审核:落待办(幂等)后把事件(附待办单号)转发前端
                            Object event = registerInterrupt(interrupt, req.getSessionId());
                            try {
                                sendObject(outputStream, "interrupt", event);
                            } catch (IOException ignored) {
                                // 客户端已断开,无需再写
                            }
                        },
                        () -> {
                            // 新的模型流开始:通知前端清空气泡里上一流的文本
                            try {
                                send(outputStream, "reset", "1");
                            } catch (IOException ignored) {
                                // 客户端已断开,无需再写
                            }
                        });
            } catch (Exception e) {
                // 流已开始,只能以事件形式回报错误(已尽力吐出的增量仍有效)
                log.warn("[智能体] 流式对话失败 | user_id={} | 错误={}", user.getUserId(), e.toString());
                try {
                    send(outputStream, "error", e.getMessage());
                } catch (IOException ignored) {
                    // 客户端已断开
                }
            } finally {
                try {
                    outputStream.write("data: [DONE]\n\n".getBytes(StandardCharsets.UTF_8));
                    outputStream.flush();
                } catch (IOException ignored) {
                    // 客户端已断开
                }
            }
        };
        return new ResponseEntity<>(body, headers, HttpStatus.OK);
    }

    /** 人工审核挂起时给顾客的等待提示(非流式路径的 reply)。 */
    private static final String REVIEW_WAITING_TEXT =
            "您的退货申请已提交,退款金额较大,需人工审核。审核结果会尽快告知您,请稍候。";

    /**
     * interrupt 载荷 → 落待办(按订单幂等)→ 返回附待办单号的事件对象。
     *
     * <p>事件对象 = ls 载荷原字段 + notification_id(待办单号)+ status(pending),
     * 前端据此渲染"审核中"并按 notification_id / mine 轮询结果。
     */
    private Object registerInterrupt(JsonNode interrupt, String sessionId) {
        if (interrupt == null || !interrupt.isObject()) {
            return null;
        }
        ReviewNotification notification =
                reviewService.registerInterrupt(interrupt, sessionId);
        log.info("[智能体] 高价退货人工审核挂起 | 待办={} | order_id={} | 金额={} | 申请人={}",
                notification.getId(), notification.getOrderId(),
                notification.getRefundAmount(), notification.getApplicantId());
        Map<String, Object> event = new LinkedHashMap<>(
                objectMapper.convertValue(interrupt, Map.class));
        event.put("notification_id", notification.getId());
        event.put("status", "pending");
        return event;
    }

    /** 发送一条 SSE 数据事件(JSON 负载)。 */
    private void send(OutputStream out, String field, String value) throws IOException {
        String json = objectMapper.writeValueAsString(java.util.Map.of(field, value == null ? "" : value));
        out.write(("data: " + json + "\n\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    /** 发送一条 SSE 数据事件(负载为任意对象,如 interrupt 事件)。 */
    private void sendObject(OutputStream out, String field, Object value) throws IOException {
        String json = objectMapper.writeValueAsString(java.util.Map.of(field, value));
        out.write(("data: " + json + "\n\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    /** 从 Authorization 头取 Bearer 令牌原文(透传给 ls-quickstart 回调工具/审计用)。 */
    private static String bearerToken(String authorization) {
        if (authorization == null || authorization.isBlank()) {
            return null;
        }
        return authorization.startsWith("Bearer ")
                ? authorization.substring("Bearer ".length()).trim()
                : authorization.trim();
    }

    /** 取当前请求的 traceId(TraceIdFilter 已写入 MDC;异步线程无法继承 ThreadLocal,故在请求线程读取)。 */
    private static String currentTraceId() {
        String t = MDC.get("traceId");
        return t == null ? "" : t;
    }
}
