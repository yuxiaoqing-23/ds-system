package com.ds.system.tools;

import com.ds.system.core.JsonUtils;
import com.ds.system.data.TicketStore;
import com.ds.system.model.UserContext;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 转人工工具,对齐 Python 版 app.tools.human:
 * 用户说"转人工"或情绪激动时创建人工工单;命中即调,不与用户争辩;
 * 工单落库后把工单号与排队信息返回给模型,由模型转告用户。
 *
 * <p>MCP 化后的形态(旧 ToolDefinition/注册表已删除):本类就是工具实现本身,
 * public 方法由 {@code DsMcpTools}(@McpTool 注解层)直接调用。
 */
@Component
public class HumanTool {

    private static final Logger log = LoggerFactory.getLogger(HumanTool.class);

    private final TicketStore ticketStore;

    public HumanTool(TicketStore ticketStore) {
        this.ticketStore = ticketStore;
    }

    /**
     * escalate_to_human:转接人工客服,创建人工工单并返回工单号与排队信息。
     *
     * <p>适用场景(满足其一即调,不要犹豫):
     * <ul>
     *   <li>用户明确说"转人工 / 找人工客服";</li>
     *   <li>用户情绪激动、强烈不满,安抚后仍无法解决;</li>
     *   <li>自助流程走不通(如已签收订单的售后、规则不允许且用户不认可)。</li>
     * </ul>
     */
    public String escalateToHuman(String reason, UserContext ctx) {
        String safeReason = reason == null ? "" : reason;
        String userId = ctx.getUserId();
        String userName = ctx.getUserName() == null ? "" : ctx.getUserName();
        log.info("[工具] escalate_to_human 被调用 | user_id={} | reason={}", userId, safeReason);
        var ticket = ticketStore.createTicket(userId, userName, safeReason);
        ObjectNode out = JsonUtils.obj();
        out.put("success", true);
        out.put("ticket_no", ticket.getTicketNo());
        out.put("status", ticket.getStatus().value);
        out.put("message", "已为您创建人工工单 " + ticket.getTicketNo()
                + "(" + ticket.getStatus().value + "),预计 2 分钟内接入,请稍候。"
                + "接入后请描述您的问题。");
        String result = JsonUtils.dump(out);
        log.info("[工具] escalate_to_human 返回 | 工单号={}", ticket.getTicketNo());
        return result;
    }
}
