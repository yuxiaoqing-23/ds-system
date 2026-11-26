package com.ds.system.mcp;

import com.ds.system.auth.UserContextHolder;
import com.ds.system.model.UserContext;
import com.ds.system.tools.HumanTool;
import com.ds.system.tools.OrderTools;
import com.ds.system.tools.ReturnTools;
import com.ds.system.tools.ShippingRagTool;
import com.ds.system.tools.WeatherTool;
import jakarta.servlet.http.HttpServletRequest;
import org.springaicommunity.mcp.annotation.McpTool;
import org.springaicommunity.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * MCP 工具暴露层(spring-ai @McpTool 注解方式):
 * <p>
 * 把 8 个业务工具以 MCP 协议暴露给 ls-quickstart(MCP Client 侧用
 * langchain 的 MCPAdapter 发现并调用)。启动时注解扫描自动注册;
 * 协议处理(initialize / tools/list / tools/call)全部由
 * spring-ai-starter-mcp-server-webmvc 承担。
 *
 * <p>职责边界(MCP 化改造后):
 * <ul>
 *   <li>本类只做「协议参数 → 工具方法参数」的映射,方法体直接调工具实现
 *       (OrderTools / ReturnTools / ...),不再经过 ToolExecutor 中间层;</li>
 *   <li>工具审计由 {@link ToolAuditAspect} 横切拦截 @McpTool 完成,
 *       异常兜底(转可读文本返回给模型)也在切面里,本类无 try/catch;</li>
 *   <li>query_order 缓存在 OrderTools 内部(key=user_id:order_no);</li>
 *   <li>超时防护在客户端(ToolTimeoutMiddleware),服务端不做。</li>
 * </ul>
 *
 * <p>安全约定:
 * <ul>
 *   <li>用户 JWT 由 AuthInterceptor 在 /mcp 路径统一校验,失败直接 401,
 *       工具方法从 {@link UserContextHolder}(ThreadLocal)取 {@link UserContext}
 *       (归属校验在工具内部原有逻辑);</li>
 *   <li>业务 session_id 由客户端经自定义头 X-Ds-Session-Id 透传,落审计 threadId。</li>
 * </ul>
 *
 * <p>参数命名约定:方法参数一律用 snake_case(order_no / order_id / user_hint / ...)——
 * spring-ai 用 Java 参数名直接生成 MCP inputSchema,若用 Java 驼峰惯例,
 * 模型看到的 schema 会变成 orderNo,与系统提示词(prompt.py 里的
 * user_hint 等)三边不一致,工具调用必失败(踩过)。
 *
 * <p>注意:spring-ai 的 MCP WebMVC 传输在同一 Servlet 请求线程内同步执行工具调用,
 * 用户身份走 {@link UserContextHolder}(ThreadLocal,请求线程内可达);
 * session_id 仍经 {@link RequestContextHolder} 从当前请求头取。
 */
@Component
public class DsMcpTools {

    private final OrderTools orderTools;
    private final ReturnTools returnTools;
    private final HumanTool humanTool;
    private final WeatherTool weatherTool;
    private final ShippingRagTool shippingRagTool;

    public DsMcpTools(OrderTools orderTools,
                      ReturnTools returnTools,
                      HumanTool humanTool,
                      WeatherTool weatherTool,
                      ShippingRagTool shippingRagTool) {
        this.orderTools = orderTools;
        this.returnTools = returnTools;
        this.humanTool = humanTool;
        this.weatherTool = weatherTool;
        this.shippingRagTool = shippingRagTool;
    }

    @McpTool(name = "query_order",
            description = "查询订单的物流信息(仅限本人购买的订单)。")
    public String queryOrder(
            @McpToolParam(description = "订单号,如 ORD20240001。", required = true) String order_no) {
        return orderTools.queryOrder(order_no, currentUser());
    }

    @McpTool(name = "query_logistics",
            description = "查询当前用户最新一笔「运输中」订单的物流信息(不需要订单号)。")
    public String queryLogistics() {
        return orderTools.queryLogistics(currentUser());
    }

    @McpTool(name = "query_user_orders",
            description = "查询当前用户的订单列表(退货流程 Step 1 用)。")
    public String queryUserOrders(
            @McpToolParam(description = "订单号,如 ORD20240001;没有则传空字符串(不要传 null)。", required = false) String order_id,
            @McpToolParam(description = "商品名提示(用户只记得商品名、不记得订单号时),如\"耳机\"。", required = false) String user_hint) {
        return orderTools.queryUserOrders(order_id, user_hint, currentUser());
    }

    @McpTool(name = "check_return_rules",
            description = "检查退货规则(退货流程 Step 4):确认该订单当前能否退货。")
    public String checkReturnRules(
            @McpToolParam(description = "订单号,如 ORD20240001。", required = true) String order_id,
            @McpToolParam(description = "商品ID,如 ORD20240001-1(从 query_user_orders 结果中获取)。", required = true) String item_id,
            @McpToolParam(description = "退货原因,可选: 七天无理由 / 质量问题 / 发错货 / 尺码不合适。", required = true) String reason) {
        return returnTools.checkReturnRules(order_id, item_id, reason, currentUser());
    }

    @McpTool(name = "submit_return_application",
            description = "提交退货申请(退货流程 Step 6):规则通过后生成售后单。")
    public String submitReturnApplication(
            @McpToolParam(description = "订单号,如 ORD20240001。", required = true) String order_id,
            @McpToolParam(description = "商品ID,如 ORD20240001-1。", required = true) String item_id,
            @McpToolParam(description = "退货原因,可选: 七天无理由 / 质量问题 / 发错货 / 尺码不合适。", required = true) String reason,
            @McpToolParam(description = "退款方式,可选: 原路退回 / 退回平台余额。", required = true) String refund_method) {
        return returnTools.submitReturnApplication(order_id, item_id, reason, refund_method, currentUser());
    }

    @McpTool(name = "escalate_to_human",
            description = "转接人工客服:创建人工工单并返回工单号与排队信息。")
    public String escalateToHuman(
            @McpToolParam(description = "转人工原因/用户诉求摘要(可选,建议带上上下文)。", required = false) String reason) {
        return humanTool.escalateToHuman(reason, currentUser());
    }

    @McpTool(name = "get_weather",
            description = "根据地址获取天气(demo 数据)。")
    public String getWeather(
            @McpToolParam(description = "城市中文名,如 北京 / 上海 / 杭州 / 波士顿(兼容旧英文名 Boston / New York)。", required = true) String address) {
        return weatherTool.getWeather(address);
    }

    @McpTool(name = "query_shipping",
            description = "查询发货地区、快递公司、运费、VIP 会员等级等信息(RAG 检索演示知识库)。")
    public String queryShipping(
            @McpToolParam(description = "用户的查询内容,如\"华东地区发什么快递,运费多少\"。", required = true) String query) {
        return shippingRagTool.queryShipping(query, currentUser());
    }

    /** 当前登录用户(AuthInterceptor 已校验 JWT 并绑定 ThreadLocal;取不到说明链路被绕过)。 */
    static UserContext currentUser() {
        UserContext user = UserContextHolder.get();
        if (user == null) {
            throw new IllegalStateException("当前 MCP 请求未携带有效的用户凭证");
        }
        return user;
    }

    /** 当前用户宽松版(取不到返回 null,审计切面用,不因取用户失败丢掉审计)。 */
    static UserContext currentUserQuietly() {
        try {
            return currentUser();
        } catch (Exception e) {
            return null;
        }
    }

    /** 业务会话标识(客户端 X-Ds-Session-Id 头透传;缺省时审计 threadId 为空)。 */
    static String sessionId() {
        return currentRequest().getHeader("X-Ds-Session-Id");
    }

    /** 会话标识宽松版(非 HTTP 上下文时返回 null,审计切面用)。 */
    static String sessionIdQuietly() {
        try {
            return sessionId();
        } catch (Exception e) {
            return null;
        }
    }

    static HttpServletRequest currentRequest() {
        ServletRequestAttributes attrs =
                (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
        if (attrs == null) {
            throw new IllegalStateException("非 HTTP 请求上下文,无法获取 MCP 请求信息");
        }
        return attrs.getRequest();
    }
}
