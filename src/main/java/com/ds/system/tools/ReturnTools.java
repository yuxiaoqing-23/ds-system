package com.ds.system.tools;

import com.ds.system.core.JsonUtils;
import com.ds.system.data.OrderStore;
import com.ds.system.data.ReturnStore;
import com.ds.system.model.Order;
import com.ds.system.model.OrderStatus;
import com.ds.system.model.RefundMethod;
import com.ds.system.model.ReturnApplication;
import com.ds.system.model.ReturnReason;
import com.ds.system.model.ReturnStatus;
import com.ds.system.model.UserContext;
import com.ds.system.model.VipLevel;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 退货流程工具,对齐 Python 版 app.tools.returns:
 * check_return_rules(提交前的规则校验)+ submit_return_application(提交并生成售后单)。
 *
 * <p>MCP 化后的形态(旧 ToolDefinition/注册表已删除):本类就是工具实现本身,
 * public 方法由 {@code DsMcpTools}(@McpTool 注解层)直接调用。
 *
 * <p>规则表(订单状态维度):
 * 待付款 → 不允许(未支付订单请先支付或取消订单);
 * 已签收 → 不允许(自助退货通道已关闭,建议转人工客服);
 * 待发货/已发货/运输中/派送中/待收货 → 允许(退款金额 = 商品小计)。
 *
 * <p>submit 通过后**同时把订单状态改为「退货中」**并失效该订单的工具缓存
 * (query_order 缓存在 OrderTools 内部,key 带 user_id,按订单号全量失效)。
 *
 * <p>会员等级自动审核(2026-11-10):普通用户生成的售后单为「待审核」,
 * 黄金/钻石/黑金会员生成的售后单直接置为「审核通过」。等级取自
 * {@link UserContext#getVipLevel()}(JwtService 每次请求回查用户表),
 * 后台改等级即时生效。与智能体侧 HITL 高价人工审核相互独立:
 * HITL 在工具执行前按金额拦截,本规则决定提交后售后单的初始状态。
 */
@Component
public class ReturnTools {

    private static final Logger log = LoggerFactory.getLogger(ReturnTools.class);

    /** 不允许自助退货的订单状态 → 原因文案。 */
    private static final java.util.Map<OrderStatus, String> NOT_ALLOWED_BY_STATUS =
            java.util.Map.of(
                    OrderStatus.PENDING_PAYMENT,
                    "订单尚未支付,无法申请退货;请先完成支付,或取消订单后重新下单。",
                    OrderStatus.DELIVERED,
                    "订单已签收,自助退货通道已关闭;如有售后需求,建议转人工客服处理。");

    /** 原因可选项直接由枚举派生,避免与 ReturnReason 的四值口径脱节。 */
    private static final String REASON_OPTIONS = ReturnReason.options();
    private static final String METHOD_OPTIONS = "原路退回 / 退回平台余额";

    private final OrderStore orderStore;
    private final ReturnStore returnStore;
    private final OrderQueryCache orderQueryCache;

    public ReturnTools(OrderStore orderStore, ReturnStore returnStore,
                       OrderQueryCache orderQueryCache) {
        this.orderStore = orderStore;
        this.returnStore = returnStore;
        this.orderQueryCache = orderQueryCache;
    }

    /** 提交前公共校验。返回 (错误 payload, 订单);通过时 payload 为 null。 */
    private Object[] validate(String orderNo, String itemId, String reason, String userId) {
        Order order = orderStore.getOrderByNo(orderNo);
        if (order == null) {
            return new Object[]{
                    error(orderNo, null, "未查询到订单 " + orderNo + "。"), null};
        }
        if (!order.getBuyerId().equals(userId)) {
            return new Object[]{
                    error(orderNo, null, "您未购买过该订单。"), null};
        }
        // 一单一商品:item_id 必须等于订单派生值 f"{order_no}-1"
        if (!itemId.equals(order.getItemId())) {
            return new Object[]{
                    error(orderNo, itemId, "商品ID不正确,该订单的商品ID应为 " + order.getItemId() + "。"),
                    order};
        }
        if (ReturnReason.of(reason) == null) {
            return new Object[]{
                    error(orderNo, itemId, "退货原因暂不支持「" + reason + "」,请从以下选项中选择: "
                            + REASON_OPTIONS + "。"),
                    order};
        }
        ReturnApplication pending = returnStore.hasPending(orderNo, itemId);
        if (pending != null) {
            return new Object[]{
                    error(orderNo, itemId, "该商品已有进行中的售后单 " + pending.getApplicationNo()
                            + "(" + pending.getStatus().value + "),请勿重复提交。"),
                    order};
        }
        String blocked = NOT_ALLOWED_BY_STATUS.get(order.getStatus());
        if (blocked != null) {
            ObjectNode node = error(orderNo, itemId, blocked + "如需帮助可让我为您转接人工客服。");
            node.put("status", order.getStatus().value);
            return new Object[]{node, order};
        }
        return new Object[]{null, order};
    }

    private static ObjectNode error(String orderNo, String itemId, String message) {
        ObjectNode node = JsonUtils.obj();
        node.put("allowed", false);
        node.put("order_id", orderNo);
        if (itemId != null) {
            node.put("item_id", itemId);
        }
        node.put("message", message);
        return node;
    }

    /**
     * check_return_rules:提交前的规则校验(退货流程 Step 4)。
     *
     * <p>校验项:订单归属 / 商品ID正确(一单一商品,应为 f"{订单号}-1") /
     * 退货原因合法 / 订单状态允许 / 无进行中的售后单。允许时返回退款金额
     * 与可选退款方式;不允许时解释原因并建议转人工。返回 JSON。
     */
    public String checkReturnRules(String orderId, String itemId, String reason, UserContext ctx) {
        String userId = ctx.getUserId();
        log.info("[工具] check_return_rules 被调用 | user_id={} | order_id={} | "
                + "item_id={} | reason={}", userId, orderId, itemId, reason);

        Object[] result = validate(orderId, itemId, reason, userId);
        ObjectNode errorPayload = (ObjectNode) result[0];
        Order order = (Order) result[1];
        if (errorPayload != null || order == null) {
            ObjectNode node = errorPayload != null
                    ? errorPayload : JsonUtils.obj().put("allowed", false)
                            .put("message", "校验未通过。");
            String out = JsonUtils.dump(node);
            log.info("[工具] check_return_rules 返回 | 不允许 | 结果: {}", out);
            return out;
        }
        ReturnReason parsedReason = ReturnReason.of(reason);
        ObjectNode node = JsonUtils.obj();
        node.put("allowed", true);
        node.put("order_id", order.getOrderNo());
        node.put("item_id", itemId);
        node.put("product_name", order.getProductName());
        node.put("reason", parsedReason.value);
        node.put("status", order.getStatus().value);
        node.put("refund_amount", order.getSubtotal());
        var methods = node.putArray("refund_methods");
        for (RefundMethod m : RefundMethod.values()) {
            methods.add(m.value);
        }
        node.put("message", String.format(
                "该商品可以退货,退款金额为 ¥%.2f。请选择退款方式: %s。",
                order.getSubtotal(), METHOD_OPTIONS));
        String out = JsonUtils.dump(node);
        log.info("[工具] check_return_rules 返回 | 允许 | 结果: {}", out);
        return out;
    }

    /**
     * submit_return_application:提交退货申请(退货流程 Step 6)。
     *
     * <p>提交前会重新执行 check_return_rules 的全部规则(防跳过步骤直接提交);
     * 通过则生成售后单号,同时把订单状态更新为「退货中」,并失效该订单的
     * query_order 缓存。返回 JSON。
     */
    public String submitReturnApplication(String orderId, String itemId, String reason,
                                          String refundMethod, UserContext ctx) {
        String userId = ctx.getUserId();
        log.info("[工具] submit_return_application 被调用 | user_id={} | order_id={} | "
                        + "item_id={} | reason={} | refund_method={}",
                userId, orderId, itemId, reason, refundMethod);

        Object[] result = validate(orderId, itemId, reason, userId);
        ObjectNode errorPayload = (ObjectNode) result[0];
        Order order = (Order) result[1];
        if (errorPayload != null || order == null) {
            ObjectNode node = errorPayload != null
                    ? errorPayload.deepCopy() : JsonUtils.obj();
            node.put("success", false);
            if (!node.has("message")) {
                node.put("message", "校验未通过。");
            }
            String out = JsonUtils.dump(node);
            log.info("[工具] submit_return_application 返回 | 拒绝提交 | 结果: {}", out);
            return out;
        }

        RefundMethod parsedMethod = RefundMethod.of(refundMethod);
        if (parsedMethod == null) {
            ObjectNode node = JsonUtils.obj();
            node.put("success", false);
            node.put("message", "退款方式暂不支持「" + refundMethod + "」,请从以下选项中选择: "
                    + METHOD_OPTIONS + "。");
            String out = JsonUtils.dump(node);
            log.info("[工具] submit_return_application 返回 | 退款方式非法 | 结果: {}", out);
            return out;
        }

        // ---- 会员等级决定售后单初始状态(2026-11-10)----
        // 普通用户 → 待审核;黄金/钻石/黑金会员 → 生成即「审核通过」。
        // vip 来自 UserContext(JwtService 每次请求回查用户表),后台改等级即时生效,
        // 不需要重新登录。注意与智能体侧 HITL 高价人工审核是两条独立门控:
        // HITL 在工具执行前按退款金额拦截,管的是"能不能提交";这里管的是
        // "提交后售后单的初始状态"。
        VipLevel vip = ctx.getVipLevel();
        ReturnStatus initialStatus = ctx.autoApproveReturn()
                ? ReturnStatus.APPROVED : ReturnStatus.PENDING_REVIEW;
        ReturnReason parsedReason = ReturnReason.of(reason);
        ReturnApplication app = returnStore.createApplication(
                order.getOrderNo(),
                userId,
                itemId,
                order.getProductName(),
                parsedReason.value,
                parsedMethod.value,
                order.getSubtotal(),
                initialStatus);
        log.info("[工具] submit_return_application 会员自动审核 | user_id={} | vip={} | 售后单初始状态={}",
                userId, vip.code(), initialStatus.value);

        // ---- 联动:订单状态 → 退货中,并失效工具缓存 ----
        Order updated = orderStore.updateOrderInfo(
                order.getOrderNo(), OrderStatus.RETURNING, null, null, null, null, null);
        int dropped = orderQueryCache.invalidateOrder(order.getOrderNo());
        log.info("[工具] submit_return_application 联动 | 订单 {} 状态 → {} | 缓存失效 {} 条",
                order.getOrderNo(), updated.getStatus().value, dropped);

        ObjectNode node = JsonUtils.obj();
        node.put("success", true);
        node.put("application_no", app.getApplicationNo());
        node.put("order_id", app.getOrderNo());
        node.put("item_id", app.getItemId());
        node.put("product_name", app.getProductName());
        node.put("reason", app.getReason());
        node.put("refund_method", app.getRefundMethod());
        node.put("refund_amount", app.getRefundAmount());
        node.put("status", app.getStatus().value);
        node.put("vip_level", vip.code());
        node.put("vip_label", vip.label());
        node.put("order_status", updated.getStatus().value);
        String followUp = ctx.autoApproveReturn()
                ? "您是" + vip.label() + ",售后单已自动审核通过,无需等待人工审核;"
                        + "平台将按所选方式安排退款,预计 1-3 个工作日到账。"
                : "后续流程:商家会在 1-3 个工作日内完成审核(审核通过 / 已拒绝均为最终状态);"
                        + "若为质量问题,请按提示上传照片;"
                        + "通过后平台将按所选方式安排退款,预计 1-3 个工作日到账。";
        node.put("message", "退货申请已提交,售后单号 " + app.getApplicationNo()
                + "(" + app.getStatus().value + "),订单 " + app.getOrderNo()
                + " 状态已更新为「" + updated.getStatus().value + "」。"
                + followUp);
        String out = JsonUtils.dump(node);
        log.info("[工具] submit_return_application 返回 | 已提交 | 售后单号={} | 订单状态={}",
                app.getApplicationNo(), updated.getStatus().value);
        return out;
    }
}
