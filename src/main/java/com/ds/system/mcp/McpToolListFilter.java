package com.ds.system.mcp;

import com.ds.system.auth.JwtService;
import com.ds.system.model.UserRole;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.http.MediaType;
import org.springframework.web.util.ContentCachingRequestWrapper;
import org.springframework.web.util.ContentCachingResponseWrapper;

/**
 * MCP 工具清单按角色过滤(tools/list 裁剪)——<b>第一道闸</b>。
 *
 * <p>为什么必须是 Servlet Filter 而不是拦截器/切面:
 * spring-ai 的 MCP WebMVC 传输把协议处理(initialize / tools/list / tools/call)
 * 全部收在自动配置的端点内部,{@code HandlerInterceptor} 只会在入口跑一次、
 * 拿不到协议方法名;而 SDK 的 addTool/removeTool 是进程级全局的
 * (无按请求过滤的 API,已字节码级验证)。Filter 能包住整个
 * DispatcherServlet 调用:请求体(方法名)与响应体(工具清单)都可缓存改写,
 * 于是「POST /mcp 且 method=tools/list」时按 JWT 角色裁剪 result.tools。
 *
 * <p>工作方式(对客户端透明):
 * <ol>
 *   <li>非 POST / 非 tools/list(initialize、notifications、tools/call...)
 *       → 原样放行;</li>
 *   <li>管理员 → 原样放行(全量 8 个工具);</li>
 *   <li>普通用户 → 读响应里的 JSON-RPC 结果(兼容 application/json 与
 *       text/event-stream 两种响应形态),按 {@link ToolPermissions}
 *       剔除无权工具,以 application/json 写回(MCP 规范允许,
 *       Python fastmcp/mcp 客户端两种 Content-Type 都能解析)。</li>
 * </ol>
 *
 * <p>取不到角色(JWT 解析失败)或响应解析失败 → <b>原样回放</b>:
 * 鉴权本是 AuthInterceptor 的职责(拦截失败它已 401),本 Filter 只做
 * 角色裁剪这一件事,不做猜测性改写,避免误伤。
 *
 * <p>与第二道闸的分工:模型若绕过清单直接 tools/call 无权工具,由
 * {@link ToolAuditAspect} 的调用前预检以可读文本驳回——双保险。
 */
public class McpToolListFilter implements Filter {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String BEARER_PREFIX = "Bearer ";

    private final JwtService jwtService;

    public McpToolListFilter(JwtService jwtService) {
        this.jwtService = jwtService;
    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        HttpServletRequest req = (HttpServletRequest) request;
        HttpServletResponse resp = (HttpServletResponse) response;

        // MCP Streamable HTTP 的协议消息都是 POST;GET(SSE 监听等)不碰
        if (!"POST".equalsIgnoreCase(req.getMethod())) {
            chain.doFilter(request, response);
            return;
        }

        // 缓存包装:请求体给 isToolsList 用,响应体给 tools 裁剪用
        ContentCachingRequestWrapper reqWrap = new ContentCachingRequestWrapper(req);
        ContentCachingResponseWrapper respWrap = new ContentCachingResponseWrapper(resp);
        chain.doFilter(reqWrap, respWrap);

        // 非 tools/list 请求(initialize / notifications/initialized / tools/call...)→ 原样回放
        if (!isToolsList(reqWrap.getContentAsByteArray())) {
            respWrap.copyBodyToResponse();
            return;
        }

        // 管理员全量,直接回放(快路径,零改写)
        UserRole role = roleOf(req);
        if (role == UserRole.ADMIN) {
            respWrap.copyBodyToResponse();
            return;
        }

        JsonNode rpc = extractJsonRpc(respWrap.getContentAsByteArray(), respWrap.getContentType());
        JsonNode tools = rpc == null ? null : rpc.path("result").path("tools");
        if (role == null || rpc == null || !tools.isArray()) {
            // 角色解析失败 / 响应不是工具清单(含 401 错误体)→ 原样回放,不猜
            respWrap.copyBodyToResponse();
            return;
        }

        byte[] filtered = filterToolsList(rpc, role);
        resp.setContentType(MediaType.APPLICATION_JSON_VALUE);
        resp.setContentLength(filtered.length);
        resp.getOutputStream().write(filtered);
    }

    /** 从 Authorization 头解析用户角色;任何失败返回 null(调用方回放不改写)。 */
    private UserRole roleOf(HttpServletRequest req) {
        String authorization = req.getHeader("Authorization");
        if (authorization == null || !authorization.startsWith(BEARER_PREFIX)) {
            return null;
        }
        try {
            return jwtService.authenticate(authorization.substring(BEARER_PREFIX.length()).trim()).getRole();
        } catch (JwtService.TokenError e) {
            return null;
        }
    }

    /** 请求体是否是 JSON-RPC 的 tools/list 方法。 */
    private static boolean isToolsList(byte[] body) {
        if (body == null || body.length == 0) {
            return false;
        }
        try {
            JsonNode root = MAPPER.readTree(body);
            return root.isObject() && "tools/list".equals(root.path("method").asText());
        } catch (Exception e) {
            return false; // 非 JSON 请求体(不该出现在 /mcp)→ 不当成清单处理
        }
    }

    /**
     * 从响应体提取 JSON-RPC 响应对象;兼容两种 Content-Type:
     * application/json(整段即 JSON)与 text/event-stream(取第一条
     * data: 帧里带 result/error 的 JSON)。
     */
    private static JsonNode extractJsonRpc(byte[] body, String contentType) {
        if (body == null || body.length == 0) {
            return null;
        }
        String text = new String(body, StandardCharsets.UTF_8);
        if (contentType != null && contentType.contains(MediaType.TEXT_EVENT_STREAM_VALUE)) {
            for (String line : text.split("\n")) {
                if (!line.startsWith("data:")) {
                    continue;
                }
                JsonNode node = tryParseObject(line.substring("data:".length()).trim());
                if (node != null && (node.has("result") || node.has("error"))) {
                    return node;
                }
            }
            return null;
        }
        return tryParseObject(text);
    }

    private static JsonNode tryParseObject(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            JsonNode node = MAPPER.readTree(text);
            return node.isObject() ? node : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** 按角色剔除无权工具,返回改写后的 JSON-RPC 响应字节。 */
    private static byte[] filterToolsList(JsonNode rpc, UserRole role) throws IOException {
        ObjectNode root = (ObjectNode) rpc;
        ObjectNode result = (ObjectNode) root.path("result");
        ArrayNode tools = (ArrayNode) result.path("tools");
        ArrayNode kept = MAPPER.createArrayNode();
        for (JsonNode tool : tools) {
            if (ToolPermissions.allows(tool.path("name").asText(""), role)) {
                kept.add(tool);
            }
        }
        result.set("tools", kept);
        return MAPPER.writeValueAsBytes(root);
    }
}
