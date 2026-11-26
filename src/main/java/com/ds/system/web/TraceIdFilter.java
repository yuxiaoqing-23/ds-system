package com.ds.system.web;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.slf4j.MDC;

/**
 * 请求链路追踪过滤器:为每个入站请求生成(或复用上游透传的)唯一 traceId。
 *
 * <p>职责:
 * <ul>
 *   <li>若入站请求带 {@code X-Trace-Id} 且非空 → 复用(实现 ds-system ↔
 *       ls-quickstart 全链路关联:本服务调用下游时带出、下游 /mcp 工具回调时带回);</li>
 *   <li>否则生成本次请求的新 traceId(UUID hex,无分隔符);</li>
 *   <li>写入 SLF4J {@link MDC}(日志 pattern 含 {@code %X{traceId}})与
 *       request attribute(控制器可读取);</li>
 *   <li>回写响应头 {@code X-Trace-Id},便于客户端用同一 traceId 关联服务端日志与审计记录;</li>
 *   <li>{@code finally} 中清理 MDC,避免线程复用污染。</li>
 * </ul>
 *
 * <p>注册见 {@code AppConfig#mcpToolListFilter} 旁的 {@code traceIdFilter} Bean,
 * URL 模式 {@code /*} 且 order 紧随 McpToolListFilter(HIGHEST_PRECEDENCE) 之后,
 * 保证业务处理 / 审计落库前 MDC 已就绪。本类不标注 {@code @Component},
 * 仅由 FilterRegistrationBean 注册(避免与自动扫描重复注册)。
 */
public class TraceIdFilter implements Filter {

    /** 透传头:上游(如本服务调 ls-quickstart 时已带出)或浏览器/网关可携带。 */
    public static final String TRACE_HEADER = "X-Trace-Id";
    /** MDC / request attribute 的键。 */
    public static final String TRACE_KEY = "traceId";

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        HttpServletRequest req = (HttpServletRequest) request;
        String incoming = req.getHeader(TRACE_HEADER);
        String traceId = (incoming != null && !incoming.isBlank())
                ? incoming.trim() : UUID.randomUUID().toString().replace("-", "");
        MDC.put(TRACE_KEY, traceId);
        try {
            req.setAttribute(TRACE_KEY, traceId);
            // 回写响应头:客户端/前端可据此把"用户看到的报错"与"服务端日志/审计记录"对齐
            if (response instanceof HttpServletResponse resp) {
                resp.setHeader(TRACE_HEADER, traceId);
            }
            chain.doFilter(req, response);
        } finally {
            MDC.remove(TRACE_KEY);
        }
    }
}
