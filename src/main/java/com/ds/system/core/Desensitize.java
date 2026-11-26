package com.ds.system.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 敏感信息脱敏:模型调用前的最后一道防线(对齐 Python 版 app.core.desensitize)。
 *
 * <ul>
 *   <li>手机号  1[3-9]xxxxxxxxx → 138****5678(前3 + **** + 后4)</li>
 *   <li>邮箱    local@domain   → z****@qq.com(本地段首字符 + **** + 完整域名)</li>
 *   <li>身份证  18位(末位可为X) → 110101********1234(前6 + ******** + 后4)</li>
 * </ul>
 *
 * <p>手机号正则用 {@code (?<!\d)...(?!\d)} 边界,避免误切更长数字串(如身份证/订单号)的一段。
 * 应用点:用户输入进入模型前脱敏;流式输出增量脱敏后推给前端。
 */
public final class Desensitize {

    private static final Pattern PHONE_RE =
            Pattern.compile("(?<!\\d)(1[3-9]\\d{9})(?!\\d)");
    private static final Pattern EMAIL_RE =
            Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
    private static final Pattern ID_CARD_RE =
            Pattern.compile("(?<!\\d)(\\d{17}[\\dXx])(?!\\d)");

    private record Masker(Pattern pattern, java.util.function.Function<String, String> fn) {
    }

    private static final List<Masker> MASKERS = List.of(
            new Masker(PHONE_RE, Desensitize::maskPhone),
            new Masker(EMAIL_RE, Desensitize::maskEmail),
            new Masker(ID_CARD_RE, Desensitize::maskIdCard));

    private Desensitize() {
    }

    /** 13812345678 → 138****5678 */
    public static String maskPhone(String value) {
        if (value.length() < 8) {
            return "****";
        }
        return value.substring(0, 3) + "****" + value.substring(value.length() - 4);
    }

    /** zhangsan@qq.com → z****@qq.com(域名保留,便于模型理解语境) */
    public static String maskEmail(String value) {
        int at = value.indexOf('@');
        if (at <= 0 || at == value.length() - 1) {
            return "****";
        }
        return value.substring(0, 1) + "****" + value.substring(at);
    }

    /** 18位身份证 → 前6 + ******** + 后4 */
    public static String maskIdCard(String value) {
        if (value.length() < 12) {
            return "****";
        }
        return value.substring(0, 6) + "********" + value.substring(value.length() - 4);
    }

    /**
     * 对文本脱敏,返回 (脱敏后文本, 命中明细列表)。
     * 命中明细:[{"type":"phone","original":"13812345678","masked":"138****5678"}, ...]
     */
    public static DesensitizeResult maskText(String text) {
        if (text == null || text.isEmpty()) {
            return new DesensitizeResult(text, List.of());
        }
        List<Map<String, String>> hits = new ArrayList<>();
        String result = text;
        // 逐类替换;每类内部倒序替换避免位置偏移(与 Python 版一致)
        for (Masker masker : MASKERS) {
            Matcher matcher = masker.pattern().matcher(result);
            StringBuilder sb = new StringBuilder();
            int lastEnd = 0;
            while (matcher.find()) {
                String original = matcher.group();
                String masked = masker.fn().apply(original);
                sb.append(result, lastEnd, matcher.start()).append(masked);
                lastEnd = matcher.end();
                Map<String, String> hit = new LinkedHashMap<>();
                hit.put("type", masker == MASKERS.get(0) ? "phone"
                        : masker == MASKERS.get(1) ? "email" : "id_card");
                hit.put("original", original);
                hit.put("masked", masked);
                hits.add(hit);
            }
            sb.append(result, lastEnd, result.length());
            result = sb.toString();
        }
        return new DesensitizeResult(result, hits);
    }

    /** 脱敏结果:脱敏后文本 + 命中明细。 */
    public record DesensitizeResult(String text, List<Map<String, String>> hits) {
        public boolean hasHits() {
            return !hits.isEmpty();
        }
    }
}
