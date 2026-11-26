package com.ds.system.core;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * JSON 工具:工具输出统一用 ObjectNode 构建(保持字段声明顺序,与 Python 版
 * json.dumps(dict) 的输出顺序一致),统一 UTF-8 不转义中文。
 */
public final class JsonUtils {

    public static final ObjectMapper MAPPER = new ObjectMapper();

    private JsonUtils() {
    }

    public static ObjectNode obj() {
        return MAPPER.createObjectNode();
    }

    /** 序列化(失败时抛出非受检异常,工具层会记录为失败)。 */
    public static String dump(ObjectNode node) {
        try {
            return MAPPER.writeValueAsString(node);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("JSON 序列化失败", e);
        }
    }
}
