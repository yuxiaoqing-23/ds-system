package com.ds.system.rag;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * RAG 向量库原始文档(演示数据),对齐 Python 版 app.rag.documents。
 *
 * <p>内容约定:xx 地区发 xx 快递、运费 xx 元、VIP 分 xx 等级。
 * 生产环境把这些文档换成真实发货政策即可,检索链路不变。
 */
@Component
public class ShippingDocuments {

    private static final List<String> SHIPPING_DOCS = List.of(
            "华东地区(江浙沪)默认发顺丰快递,首重运费 12 元/公斤,次日达。",
            "华南地区(广东、福建)发中通快递,首重运费 10 元/公斤,时效 2-3 天。",
            "北京地区发京东快递,运费 15 元/公斤,次日达。",
            "西部地区(四川、陕西)发邮政 EMS,运费 18 元/公斤,时效 5-7 天。",
            "华中地区(湖北、湖南)发圆通快递,运费 11 元/公斤,时效 2-4 天。",
            "东北地区(辽宁、吉林)发韵达快递,运费 13 元/公斤,时效 3-5 天。",
            "VIP 会员分三个等级:普通会员、银卡会员、金卡会员;银卡会员运费 9 折,金卡会员免运费。");

    /** 返回原始文档列表(每条带 source 元数据,便于追溯)。 */
    public List<Document> loadDocuments() {
        List<Document> docs = new ArrayList<>();
        for (int i = 0; i < SHIPPING_DOCS.size(); i++) {
            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("source", "shipping_policy_" + i);
            docs.add(new Document(SHIPPING_DOCS.get(i), metadata));
        }
        return docs;
    }
}
