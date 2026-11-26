package com.ds.system.tools;

import com.ds.system.model.UserContext;
import com.ds.system.rag.Document;
import com.ds.system.rag.TfidfRetriever;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * query_shipping 工具:RAG 检索发货/运费/VIP 信息,对齐 Python 版 app.rag.retriever。
 *
 * <p>MCP 化后的形态(旧 ToolDefinition/注册表已删除):本类就是工具实现本身,
 * public 方法由 {@code DsMcpTools}(@McpTool 注解层)直接调用。
 *
 * <p>流程:query → retriever.retrieve(top_k=3) → 命中文档拼成上下文字符串返回;
 * 模型基于返回内容组织回答,不自行编造。
 */
@Component
public class ShippingRagTool {

    private static final Logger log = LoggerFactory.getLogger(ShippingRagTool.class);

    private final TfidfRetriever retriever;

    public ShippingRagTool(TfidfRetriever retriever) {
        this.retriever = retriever;
    }

    /**
     * query_shipping:查询发货地区、快递公司、运费、VIP 会员等级等信息
     * (RAG 检索演示知识库)。
     */
    public String queryShipping(String query, UserContext ctx) {
        log.info("[RAG 工具] query_shipping 被调用 | query={}", query);
        List<Document> docs = retriever.retrieve(query, 3);
        if (docs.isEmpty()) {
            log.warn("[RAG 工具] 未检索到相关内容,返回兜底文案");
            return "未检索到相关的发货/运费/VIP 信息";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < docs.size(); i++) {
            sb.append("[相关资料").append(i + 1).append("] ")
                    .append(docs.get(i).getPageContent()).append("\n");
        }
        if (sb.length() > 0) {
            sb.setLength(sb.length() - 1);
        }
        String result = sb.toString();
        log.info("[RAG 工具] 已返回 {} 条命中文档作为上下文", docs.size());
        return result;
    }
}
