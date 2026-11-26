package com.ds.system.tools;

import com.ds.system.core.JsonUtils;
import com.ds.system.data.OrderStore;
import com.ds.system.model.Order;
import com.ds.system.model.OrderStatus;
import com.ds.system.model.UserContext;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 订单查询工具,对齐 Python 版 app.tools.order:
 * query_order(按订单号查物流)/ query_logistics(查最新运输中订单)/
 * query_user_orders(按订单号或商品名查订单列表)。
 *
 * <p>MCP 化后的形态(旧 ToolDefinition/注册表已删除):本类就是工具实现本身,
 * public 方法由 {@code DsMcpTools}(@McpTool 注解层)直接调用;
 * 缓存/审计/超时等横切关注点分别由本类内部(缓存)与
 * {@code ToolAuditAspect}(审计)、客户端 ToolTimeoutMiddleware(超时)承担。
 *
 * <p>安全规则(需求3):当前登录用户查询的订单号与购买人不符时,返回
 * "您未购买过该订单",不泄露订单详情(收件人/物流信息)。
 *
 * <p>缓存规则(需求:query_order 缓存移入工具内部):
 * key = user_id:order_no——按订单号做 key 会击穿归属校验(用户 B 命中
 * 用户 A 的缓存),必须带上 user_id;订单编辑(OrderController)与退货提交
 * (ReturnTools)后由调用方 invalidateOrder 失效,语义与旧 ToolExecutor 一致。
 */
@Component
public class OrderTools {

    private static final Logger log = LoggerFactory.getLogger(OrderTools.class);

    /** demo 数据时间为 UTC,展示格式与 Python 版 strftime("%Y-%m-%d %H:%M") 一致。 */
    private static final DateTimeFormatter TIME_FMT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneOffset.UTC);

    private final OrderStore orderStore;
    private final OrderQueryCache orderQueryCache;

    public OrderTools(OrderStore orderStore, OrderQueryCache orderQueryCache) {
        this.orderStore = orderStore;
        this.orderQueryCache = orderQueryCache;
    }

    /** 订单详情文本(query_order 的返回格式;首行固定为"订单号: xxx")。 */
    static String orderDetailText(Order order) {
        return String.join("\n",
                "订单号: " + order.getOrderNo(),
                "订单状态: " + order.getStatus().value,
                "购买人: " + order.getBuyerName(),
                "收件人: " + order.getRecipient(),
                String.format("商品: %s x%d(¥%.2f)",
                        order.getProductName(), order.getQuantity(), order.getUnitPrice()),
                String.format("订单金额: ¥%.2f", order.getTotalAmount()),
                "物流信息: " + order.getLogisticsInfo());
    }

    /** 订单摘要(列表场景用):产品表合并后商品字段摊平在订单摘要上。 */
    static ObjectNode orderBrief(Order order) {
        ObjectNode node = JsonUtils.obj();
        node.put("order_no", order.getOrderNo());
        node.put("status", order.getStatus().value);
        node.put("created_at", TIME_FMT.format(order.getCreatedAt()));
        node.put("total_amount", order.getTotalAmount());
        node.put("item_id", order.getItemId());
        node.put("product_id", order.getProductId());
        node.put("product_name", order.getProductName());
        node.put("quantity", order.getQuantity());
        node.put("unit_price", order.getUnitPrice());
        node.put("subtotal", order.getSubtotal());
        node.put("logistics_info", order.getLogisticsInfo());
        return node;
    }

    /**
     * query_order:按订单号查物流(仅限本人购买的订单)。
     *
     * <p>缓存:同一用户重复查同一订单命中本地 map,直接返回不走查询
     * (key=user_id:order_no,归属校验不会被击穿)。
     */
    public String queryOrder(String orderNo, UserContext ctx) {
        log.info("[工具] query_order 被调用 | order_no={} | user_id={}",
                orderNo, ctx.getUserId());

        String cached = orderQueryCache.get(ctx.getUserId(), orderNo);
        if (cached != null) {
            log.info("[工具缓存] 命中,直接返回不走工具 | query_order | order_no={} | user_id={} | 缓存条目={}",
                    orderNo, ctx.getUserId(), orderQueryCache.size());
            return cached;
        }
        log.info("[工具缓存] 未命中,执行工具调用 | query_order | order_no={} | user_id={}",
                orderNo, ctx.getUserId());

        Order order = orderStore.getOrderByNo(orderNo);
        if (order == null) {
            String result = "未查询到订单 " + orderNo;
            log.info("[工具] query_order 返回 | order_no={} | 结果: {}", orderNo, result);
            return result;
        }
        // 归属校验:订单购买人不是当前用户 → 不泄露任何订单信息
        if (!order.getBuyerId().equals(ctx.getUserId())) {
            String result = "您未购买过该订单";
            log.info("[工具] query_order 返回 | order_no={} | 结果: {}(归属校验未通过)",
                    orderNo, result);
            return result;
        }
        String result = orderDetailText(order);
        log.info("[工具] query_order 返回 | order_no={} | 结果: {}", orderNo, result);

        if (!result.isBlank()) {
            orderQueryCache.put(ctx.getUserId(), orderNo, result);
            log.info("[工具缓存] 已写入 | query_order | order_no={} | user_id={} | 缓存条目={}",
                    orderNo, ctx.getUserId(), orderQueryCache.size());
        }
        return result;
    }

    /**
     * query_logistics:查当前用户最新一笔「运输中」订单(不需要订单号)。
     *
     * <p>适用场景:用户问"我的包裹到哪了 / 订单到哪了"但没有提供订单号。
     * 返回 JSON:found=true 时带订单号/商品/物流;found=false 时说明原因。
     */
    public String queryLogistics(UserContext ctx) {
        String userId = ctx.getUserId();
        log.info("[工具] query_logistics 被调用 | user_id={}(取最新一笔运输中订单)", userId);
        Order order = orderStore.getLatestOrderByStatus(userId, OrderStatus.IN_TRANSIT);
        if (order == null) {
            ObjectNode node = JsonUtils.obj();
            node.put("found", false);
            node.put("message", "您当前没有运输中的订单。可以告诉我订单号,"
                    + "或用 query_user_orders 查看您的全部订单。");
            String result = JsonUtils.dump(node);
            log.info("[工具] query_logistics 返回 | user_id={} | 结果: {}", userId, result);
            return result;
        }
        ObjectNode node = JsonUtils.obj();
        node.put("found", true);
        node.put("order_no", order.getOrderNo());
        node.put("status", order.getStatus().value);
        node.put("created_at", TIME_FMT.format(order.getCreatedAt()));
        node.put("item_id", order.getItemId());
        node.put("product_name", order.getProductName());
        node.put("quantity", order.getQuantity());
        node.put("total_amount", order.getTotalAmount());
        node.put("logistics_info", order.getLogisticsInfo());
        node.put("message", "为您查到最新一笔运输中的订单 " + order.getOrderNo() + "。");
        String result = JsonUtils.dump(node);
        log.info("[工具] query_logistics 返回 | user_id={} | 结果: {}", userId, result);
        return result;
    }

    /**
     * query_user_orders:查询当前用户的订单列表(退货流程 Step 1 用)。
     *
     * <p>三种用法(按提示词工作流):
     * <ul>
     *   <li>有订单号:orderId 传订单号,返回该订单详情(需属于当前用户);</li>
     *   <li>只有商品名:orderId 传空、userHint 传商品名,按商品名模糊匹配订单;</li>
     *   <li>都没给:返回当前用户全部订单摘要(多笔时由用户选择)。</li>
     * </ul>
     * 参数名与 Python 原版/系统提示词一致:order_id / user_hint。
     */
    public String queryUserOrders(String orderId, String userHint, UserContext ctx) {
        String userId = ctx.getUserId();
        log.info("[工具] query_user_orders 被调用 | user_id={} | order_id={} | user_hint={}",
                userId, orderId, userHint);

        // ---- 用法一:按订单号精查 ----
        if (orderId != null && !orderId.isBlank()) {
            Order order = orderStore.getOrderByNo(orderId);
            ObjectNode node = JsonUtils.obj();
            if (order == null) {
                node.put("found", false);
                node.put("message", "未查询到订单 " + orderId + "。");
            } else if (!order.getBuyerId().equals(userId)) {
                // 归属校验:不泄露任何订单信息
                node.put("found", false);
                node.put("message", "您未购买过该订单。");
            } else {
                node.put("found", true);
                node.put("total", 1);
                node.putArray("orders").add(orderBrief(order));
                node.put("message", "查到您的订单 " + order.getOrderNo()
                        + "(" + order.getStatus().value + ")。");
            }
            String result = JsonUtils.dump(node);
            log.info("[工具] query_user_orders 返回 | order_id={} | 结果: {}",
                    orderId, result);
            return result;
        }

        // ---- 用法二:按商品名模糊匹配 ----
        if (userHint != null && !userHint.isBlank()) {
            List<Order> hits = orderStore.findOrdersByProductName(userId, userHint.trim());
            ObjectNode node = JsonUtils.obj();
            node.put("found", !hits.isEmpty());
            node.put("total", hits.size());
            var orders = node.putArray("orders");
            for (Order o : hits) {
                orders.add(orderBrief(o));
            }
            node.put("message", hits.isEmpty()
                    ? "您的订单里没有「" + userHint + "」相关商品。"
                    : "按商品名「" + userHint + "」为您找到 " + hits.size() + " 笔订单。");
            String result = JsonUtils.dump(node);
            log.info("[工具] query_user_orders 返回 | user_hint={} | 结果: {}",
                    userHint, result);
            return result;
        }

        // ---- 用法三:全部订单摘要 ----
        List<Order> orders = orderStore.listOrdersByUser(userId);
        ObjectNode node = JsonUtils.obj();
        node.put("found", !orders.isEmpty());
        node.put("total", orders.size());
        var ordersArray = node.putArray("orders");
        for (Order o : orders) {
            ordersArray.add(orderBrief(o));
        }
        node.put("message", orders.isEmpty()
                ? "您当前没有订单。"
                : "您共有 " + orders.size() + " 笔订单。");
        String result = JsonUtils.dump(node);
        log.info("[工具] query_user_orders 返回 | user_id={} | 共 {} 笔",
                userId, orders.size());
        return result;
    }
}
