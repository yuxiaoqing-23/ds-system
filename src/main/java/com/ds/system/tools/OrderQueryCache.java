package com.ds.system.tools;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * query_order 本地 map 缓存,对齐 Python 版 app.middleware.tool_cache。
 *
 * <p>安全边界(关键设计):工具内部有"购买人归属校验",若缓存只按 order_no 做 key,
 * 用户 B 会命中用户 A 缓存的订单详情——直接击穿归属校验。因此缓存 key 取
 * {@code user_id:order_no}:同一用户重复查同一订单才命中,不同用户各自独立。
 *
 * <p>语义:只缓存工具正常返回的结果;进程内 map,服务重启即清空;
 * 无 TTL、无淘汰(演示数据量小;接真实数据源时应补 TTL/容量上限)。
 */
@Component
public class OrderQueryCache {

    private static final Logger log = LoggerFactory.getLogger(OrderQueryCache.class);

    /** key = f"{user_id}:{order_no}",value = 工具返回的订单详情文本。 */
    private final Map<String, String> cache = new ConcurrentHashMap<>();

    public static String cacheKey(String userId, String orderNo) {
        return userId + ":" + orderNo;
    }

    public String get(String userId, String orderNo) {
        return cache.get(cacheKey(userId, orderNo));
    }

    public void put(String userId, String orderNo, String content) {
        cache.put(cacheKey(userId, orderNo), content);
    }

    /**
     * 按订单号失效缓存(订单管理编辑订单 / 退货提交改订单状态后调用)。
     * key 形如 f"{user_id}:{order_no}",按后缀匹配全部删除。返回删除条目数。
     */
    public int invalidateOrder(String orderNo) {
        String suffix = ":" + orderNo;
        int removed = 0;
        for (Map.Entry<String, String> entry : cache.entrySet()) {
            if (entry.getKey().endsWith(suffix)) {
                cache.remove(entry.getKey());
                removed++;
            }
        }
        if (removed > 0) {
            log.info("[工具缓存] 订单编辑后失效 | order_no={} | 删除条目={}", orderNo, removed);
        }
        return removed;
    }

    public int size() {
        return cache.size();
    }

    public void clear() {
        cache.clear();
    }
}
