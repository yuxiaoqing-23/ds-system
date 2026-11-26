package com.ds.system.tools;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 天气查询工具(demo 数据,无外部依赖),对齐 Python 版 app.tools.weather。
 *
 * <p>MCP 化后的形态(旧 ToolDefinition/注册表已删除):本类就是工具实现本身,
 * public 方法由 {@code DsMcpTools}(@McpTool 注解层)直接调用。
 *
 * <p>2026-10-15 长期记忆改造:**城市 key 全部改成中文**,与 ls-quickstart
 * {@code app.memo.weather_rules.CITY_NAMES} 的 16 城逐字一致 —— 记忆里的
 * {@code home_city} 是中文城市名,作为 {@code address} 原样传进来,
 * **不存在任何中英映射层**(之前靠英文 key 是历史遗留)。
 * 表里额外保留 4 个英文别名(Boston / New York / Beijing / Shanghai),
 * 只为兼容旧提示词与旧测试,大小写不敏感。
 *
 * <p>模型根据 address 参数调用;地址不在演示表内时返回"未知地址",
 * 由模型自行组织回复,不要把猜测当真报给用户。
 *
 * <p>输出为完整天气摘要(天气现象/温度/湿度/风力/空气质量/出行建议),
 * 与 Python 版 app.tools.weather 逐字段一致;旧测试断言依赖关键词
 * (如"波士顿"含"晴朗""22"、"纽约"含"下雨""15"),扩充字段时勿删这些关键词。
 */
@Component
public class WeatherTool {

    private static final Logger log = LoggerFactory.getLogger(WeatherTool.class);

    /** 16 城中文假数据(与 ls-quickstart 的 CITY_NAMES 一一对应)。 */
    private static final Map<String, String> WEATHER_MAP = new LinkedHashMap<>() {
        {
            put("北京", "多云，温度28摄氏度，湿度55%，东南风2级，空气质量良，注意防晒补水");
            put("上海", "阴，温度25摄氏度，湿度70%，东风3级，空气质量优，体感舒适");
            put("深圳", "雷阵雨，温度31摄氏度，湿度82%，南风3级，空气质量优，出门记得带伞");
            put("杭州", "晴，温度26摄氏度，湿度60%，东南风2级，空气质量优，适宜户外散步");
            put("广州", "多云，温度30摄氏度，湿度78%，南风2级，空气质量良，注意防暑");
            put("成都", "阴，温度23摄氏度，湿度75%，微风1级，空气质量良，体感阴凉");
            put("西安", "晴，温度27摄氏度，湿度45%，西风2级，空气质量良，昼夜温差较大");
            put("武汉", "多云，温度29摄氏度，湿度68%，东南风3级，空气质量良，午间较热");
            put("南京", "小雨，温度24摄氏度，湿度72%，东风3级，空气质量优，出行请携带雨具");
            put("重庆", "雾，温度22摄氏度，湿度85%，微风1级，空气质量良，注意行车安全");
            put("苏州", "多云，温度26摄氏度，湿度65%，东风2级，空气质量优，适宜出行");
            put("天津", "晴，温度25摄氏度，湿度50%，西北风3级，空气质量良，体感清爽");
            put("长沙", "阵雨，温度28摄氏度，湿度76%，南风2级，空气质量优，随身备伞");
            put("郑州", "多云，温度27摄氏度，湿度52%，北风3级，空气质量良，适宜户外活动");
            put("纽约", "下雨，温度15摄氏度，湿度86%，东北风4级，空气质量优，出行请携带雨具");
            put("波士顿", "晴朗，温度22摄氏度，湿度48%，西北风3级，空气质量优，适宜户外活动");
        }
    };

    /** 旧英文名 → 中文标准名(仅兼容旧提示词/旧测试,不是 address 映射层)。 */
    private static final Map<String, String> LEGACY_ALIASES = Map.of(
            "boston", "波士顿",
            "new york", "纽约",
            "newyork", "纽约",
            "beijing", "北京",
            "shanghai", "上海");

    /**
     * 16 城中文名单(管理页纠错下拉用)。与 {@code WEATHER_MAP} 同源,
     * 也必须与 ls-quickstart {@code app.memo.weather_rules.CITY_NAMES} 逐字一致。
     */
    public static List<String> cities() {
        return List.copyOf(WEATHER_MAP.keySet());
    }

    /** get_weather:根据地址获取天气(demo 数据,不需要用户上下文)。 */
    public String getWeather(String address) {
        log.info("[工具] get_weather 被调用 | address={}", address);
        String key = address == null ? "" : address.trim();
        if (!WEATHER_MAP.containsKey(key)) {
            key = LEGACY_ALIASES.getOrDefault(key.toLowerCase(Locale.ROOT), key);
        }
        String result = WEATHER_MAP.getOrDefault(key, "未知地址");
        log.info("[工具] get_weather 返回 | address={} | 结果: {}", address, result);
        return result;
    }
}
