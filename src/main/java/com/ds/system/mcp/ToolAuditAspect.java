package com.ds.system.mcp;

import com.ds.system.core.JsonUtils;
import com.ds.system.data.AuditStore;
import com.ds.system.model.AuditLog;
import com.ds.system.model.EventType;
import com.ds.system.model.Status;
import com.ds.system.model.UserContext;
import com.ds.system.model.UserRole;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;

/**
 * 工具审计切面:AOP 横切拦截所有 @McpTool 方法,一处覆盖全部 MCP 工具。
 *
 * <p>取代旧 ToolExecutor 的审计职责(MCP 化改造后 ToolExecutor 已删除):
 * 工具方法保持纯业务逻辑,审计作为横切关注点声明式织入。
 *
 * <p>职责(对齐旧 ToolExecutor.execute 的语义):
 * <ol>
 *   <li>权限预检:按 {@link ToolPermissions} 校验当前用户角色是否有权使用该工具,
 *       无权 → 记 FAILED 审计 + 返回可读驳回文本(模型可据此自我纠正);</li>
 *   <li>审计:每次工具调用记录一条 tool 事件(用户/工具名/参数/结果/状态);</li>
 *   <li>异常兜底:工具抛异常时转成可读文本返回给模型
 *       ("工具执行失败: ..."),不让 MCP 协议层报错——与旧
 *       ToolExecutor catch ExecutionException 后的行为一致。</li>
 * </ol>
 *
 * <p>为什么用 @annotation 切 @McpTool 而不是切 tools 包:
 * 工具名以注解声明的为准(方法名与工具名不一定一致,如 queryOrder → query_order),
 * 且工具实现类上不需要知道审计的存在。
 *
 * <p>AOP 生效前提(已源码级验证):
 * <ul>
 *   <li>DsMcpTools 无接口 → CGLIB 代理(Spring 6.2 的 CglibAopProxy 在
 *       构造参数非空时走 Enhancer.create(argTypes, args),不依赖 Objenesis,
 *       构造器注入的 bean 可被代理);</li>
 *   <li>spring-ai 的注解扫描 BPP 只实现 BeanPostProcessor(非 Ordered),
 *       而自动代理创建器(AutoProxyCreator)在 Ordered 组先注册先执行,
 *       因此扫描器 postProcessAfterInitialization 收到的是**代理对象**,
 *       toolMethod.invoke(代理) 会走进拦截器链;</li>
 *   <li>主启动类显式 {@code @EnableAspectJAutoProxy} 保证 APC 先于所有
 *       自动配置注册,不依赖 Boot AopAutoConfiguration 的装配顺序。</li>
 * </ul>
 *
 * <p>健壮性约定(与旧 ToolExecutor.auditTool 一致):
 * 审计写库自身失败只告警,绝不影响工具返回。
 *
 * <p>注意:spring-ai 的 MCP WebMVC 传输在同一 Servlet 请求线程内同步执行
 * 工具调用,因此可用 RequestContextHolder 取当前请求(用户属性 + 透传头)。
 */
@Aspect
@Component
public class ToolAuditAspect {

    private static final Logger log = LoggerFactory.getLogger(ToolAuditAspect.class);

    private final AuditStore auditStore;

    public ToolAuditAspect(AuditStore auditStore) {
        this.auditStore = auditStore;
    }

    @Around(value = "@annotation(mcpTool)", argNames = "pjp,mcpTool")
    public Object auditToolCall(ProceedingJoinPoint pjp,
                                org.springaicommunity.mcp.annotation.McpTool mcpTool) throws Throwable {
        String toolName = mcpTool.name();
        String argsJson = argsToJson(pjp);
        UserContext ctx = currentUserOrNull();
        String sessionId = DsMcpTools.sessionIdQuietly();

        // 权限预检(第二道闸):角色无权使用的工具直接以可读文本驳回,不进工具体。
        // 与 McpToolListFilter 的清单过滤互补——模型绕过清单硬调时这里兜底;
        // 审计记 FAILED,前端/审计页能看到"谁在什么时候被权限拦了"。
        if (!ToolPermissions.allows(toolName, ctx == null ? UserRole.USER : ctx.getRole())) {
            String denied = "权限不足:当前用户角色无权使用工具 " + toolName
                    + "(该工具仅管理员可用),请使用查询类功能或引导用户转人工";
            log.warn("[工具审计] {} 调用被权限拦截 | user_id={} | role={}",
                    toolName, ctx == null ? "-" : ctx.getUserId(),
                    ctx == null ? "-" : ctx.getRole().code());
            audit(toolName, argsJson, ctx, sessionId, Status.FAILED, null, null, denied);
            return denied;
        }

        long startMs = System.currentTimeMillis();
        try {
            Object result = pjp.proceed();
            int latency = (int) (System.currentTimeMillis() - startMs);
            audit(toolName, argsJson, ctx, sessionId, Status.SUCCESS, latency,
                    result == null ? null : String.valueOf(result), null);
            log.info("[工具审计] {} 执行成功 | user_id={} | 耗时={}ms",
                    toolName, ctx == null ? "-" : ctx.getUserId(), latency);
            return result;
        } catch (Throwable e) {
            // 异常兜底:转可读文本返回给模型自我纠正,不让协议层抛错
            String message = "工具执行失败: " + e.getMessage();
            int latency = (int) (System.currentTimeMillis() - startMs);
            log.warn("[工具审计] {} 执行异常,降级为可读文本 | 错误={}", toolName, e.toString());
            audit(toolName, argsJson, ctx, sessionId, Status.FAILED, latency, null, message);
            return message;
        }
    }

    /**
     * 把工具方法参数重建成 JSON(模型视角的入参)。
     *
     * <p>参数名来自方法签名(pom 已开 -parameters,spring-ai 生成 schema
     * 同样依赖);取不到时退化为 arg0..argN。null 参数跳过(可选参数未传)。
     */
    private String argsToJson(ProceedingJoinPoint pjp) {
        Object[] args = pjp.getArgs();
        String[] names = null;
        if (pjp.getSignature() instanceof MethodSignature sig) {
            names = sig.getParameterNames();
        }
        ObjectNode node = JsonUtils.obj();
        for (int i = 0; i < args.length; i++) {
            if (args[i] == null) {
                continue;
            }
            String key = (names != null && i < names.length && names[i] != null)
                    ? names[i] : "arg" + i;
            node.put(key, String.valueOf(args[i]));
        }
        return JsonUtils.dump(node);
    }

    /** 当前登录用户(AuthInterceptor 在 /mcp 已校验 JWT;取不到只跳过审计字段,不阻断)。 */
    private UserContext currentUserOrNull() {
        try {
            return DsMcpTools.currentUserQuietly();
        } catch (Exception e) {
            log.warn("[工具审计] 取当前用户失败(审计 user 字段留空): {}", e.toString());
            return null;
        }
    }

    /** 工具审计落库(写库失败只告警,不影响主流程)。 */
    private void audit(String toolName, String argsJson, UserContext ctx, String sessionId,
                       Status status, Integer latencyMs, String output, String errorMessage) {
        try {
            AuditLog record = new AuditLog();
            if (ctx != null) {
                record.setUserId(ctx.getUserId());
                record.setUserName(ctx.getUserName());
            }
            record.setEventType(EventType.TOOL);
            record.setStatus(status);
            record.setThreadId(sessionId);
            record.setToolName(toolName);
            record.setToolInput(argsJson);
            record.setToolOutput(output);
            record.setErrorMessage(errorMessage);
            // 链路追踪:TraceIdFilter 已把入站 X-Trace-Id(来自 ls-quickstart /mcp 回调)写入 MDC
            record.setTraceId(MDC.get("traceId"));
            record.setLatencyMs(latencyMs);
            auditStore.write(record);
        } catch (Exception e) {
            log.warn("[审计] 工具审计写库失败(不影响主流程) | tool={} | 错误={}",
                    toolName, e.toString());
        }
    }
}
