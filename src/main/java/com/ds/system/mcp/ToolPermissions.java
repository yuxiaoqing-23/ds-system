package com.ds.system.mcp;

import com.ds.system.model.UserRole;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * MCP 工具的角色权限矩阵——<b>单一事实来源</b>(single source of truth)。
 *
 * <p>消费方三处,都必须引用本类,不允许各自硬编码工具名清单:
 * <ul>
 *   <li>{@link McpToolListFilter}:tools/list 按角色裁剪,模型根本看不到
 *       无权工具(第一道闸);</li>
 *   <li>{@link ToolAuditAspect}:tools/call 调用前权限预检,模型硬调
 *       无权工具时以可读文本驳回(第二道闸);</li>
 *   <li>测试:断言各角色可见工具集合。</li>
 * </ul>
 *
 * <p>矩阵(与需求确认结论一致):
 * <table border="1">
 *   <tr><th>工具</th><th>普通用户</th><th>管理员</th><th>说明</th></tr>
 *   <tr><td>query_order / query_logistics / query_user_orders</td><td>✓</td><td>✓</td><td>查订单/物流</td></tr>
 *   <tr><td>get_weather</td><td>✓</td><td>✓</td><td>查天气</td></tr>
 *   <tr><td>query_shipping</td><td>✓</td><td>✓</td><td>查发货方式/运费(RAG)</td></tr>
 *   <tr><td>escalate_to_human</td><td>✓</td><td>✓</td><td>转人工(普通用户退货诉求的出口)</td></tr>
 *   <tr><td>check_return_rules</td><td>✗</td><td>✓</td><td>退货流程 Step 4,仅管理员</td></tr>
 *   <tr><td>submit_return_application</td><td>✗</td><td>✓</td><td>退货流程 Step 6,仅管理员</td></tr>
 * </table>
 *
 * <p>新增工具时在这里登记(默认 USER 级);未登记的工具按 USER 级放行——
 * 防止 spring-ai 自动注册了新工具却被权限矩阵误杀。
 */
public final class ToolPermissions {

    private static final Map<String, UserRole> MIN_ROLE;

    static {
        Map<String, UserRole> m = new LinkedHashMap<>();
        // ---- 查询类:两种角色都可用 ----
        m.put("query_order", UserRole.USER);
        m.put("query_logistics", UserRole.USER);
        m.put("query_user_orders", UserRole.USER);
        m.put("get_weather", UserRole.USER);
        m.put("query_shipping", UserRole.USER);
        m.put("escalate_to_human", UserRole.USER);
        // ---- 退货流程写操作:仅管理员 ----
        m.put("check_return_rules", UserRole.ADMIN);
        m.put("submit_return_application", UserRole.ADMIN);
        MIN_ROLE = Collections.unmodifiableMap(m);
    }

    private ToolPermissions() {
    }

    /** 工具要求的最低角色;未登记工具按 USER 级(放行)。 */
    public static UserRole requiredRole(String toolName) {
        return MIN_ROLE.getOrDefault(toolName, UserRole.USER);
    }

    /** 该角色能否使用该工具(role 为 null 按最低权限 USER 处理)。 */
    public static boolean allows(String toolName, UserRole role) {
        UserRole effective = role == null ? UserRole.USER : role;
        return effective.allows(requiredRole(toolName));
    }

    /** 该角色可见的工具名集合(排序,稳定输出便于测试与日志)。 */
    public static List<String> toolsFor(UserRole role) {
        UserRole effective = role == null ? UserRole.USER : role;
        return MIN_ROLE.entrySet().stream()
                .filter(e -> effective.allows(e.getValue()))
                .map(Map.Entry::getKey)
                .collect(Collectors.toCollection(TreeSet::new))
                .stream().toList();
    }
}
