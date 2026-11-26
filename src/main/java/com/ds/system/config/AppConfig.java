package com.ds.system.config;

import com.ds.system.auth.AuthInterceptor;
import com.ds.system.auth.CurrentUserArgumentResolver;
import com.ds.system.auth.JwtService;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.core.task.TaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * Web 层配置:JSON 字段命名(snake_case,对齐 Python 版接口契约)、JWT 拦截器、
 * 当前用户参数解析器、SSE 流式线程池、定时任务开关。
 *
 * <p>@EnableScheduling:高价退货人工审核待办的 30 分钟超时扫描
 * (agentout/ReviewTimeoutScheduler,间隔见 AppSettings.review_timeout_scan_seconds)。
 */
@Configuration
@EnableScheduling
public class AppConfig implements WebMvcConfigurer {

    /**
     * JSON 序列化使用 snake_case:Java 的 orderNo 输出为 order_no,
     * 与 Python 版 FastAPI(Pydantic 默认 snake_case)的接口字段完全一致,
     * 前端契约(请求/响应字段名)零转换。
     */
    @Bean
    public Jackson2ObjectMapperBuilderCustomizer snakeCaseCustomizer() {
        return builder -> builder.propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE);
    }

    /**
     * MVC 异步执行线程池(StreamingResponseBody / SSE 智能体循环是阻塞式,
     * 不能占用 Tomcat 工作线程)。Spring MVC 约定优先使用名为 mvcTaskExecutor
     * 的 AsyncTaskExecutor Bean;sseExecutor 为别名,便于按语义引用。
     */
    @Bean(name = {"mvcTaskExecutor", "sseExecutor"})
    public TaskExecutor mvcTaskExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(4);
        executor.setMaxPoolSize(16);
        executor.setQueueCapacity(64);
        executor.setThreadNamePrefix("sse-agent-");
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.initialize();
        return executor;
    }

    @Autowired
    private JwtService jwtService;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new AuthInterceptor(jwtService))
                // /api/** 业务接口 + /mcp MCP Server 端点(工具发现/调用都要校验用户 JWT)
                .addPathPatterns("/api/**", "/mcp")
                // 登录接口与健康检查放行(对齐 Python 版:登录不校验 JWT)
                .excludePathPatterns("/api/auth/login", "/api/health");
    }

    @Override
    public void addArgumentResolvers(java.util.List<HandlerMethodArgumentResolver> resolvers) {
        resolvers.add(new CurrentUserArgumentResolver());
    }

    /**
     * MCP 工具清单角色过滤器:POST /mcp 的 tools/list 按 JWT 角色裁剪
     * (普通用户看不到 check_return_rules / submit_return_application)。
     *
     * <p>为什么用 Filter:spring-ai MCP 的协议处理收在端点内部,拦截器/切面
     * 够不着 tools/list 这一层;SDK 也无按请求过滤工具的 API。详见
     * {@link com.ds.system.mcp.McpToolListFilter} 类注释。
     *
     * <p>url pattern 同时注册 "/mcp" 与 "/mcp/*":端点恰好是 /mcp 时前者命中,
     * 带子路径(如 /mcp/messages)时后者命中;同一 Filter 匹配多个 pattern
     * 按 Servlet 规范只执行一次,不会重复包装。order 设为最高优先级,
     * 保证请求/响应体缓存包装包在最外层。
     */
    @Bean
    public FilterRegistrationBean<com.ds.system.mcp.McpToolListFilter> mcpToolListFilter(
            JwtService jwtService) {
        FilterRegistrationBean<com.ds.system.mcp.McpToolListFilter> registration =
                new FilterRegistrationBean<>(new com.ds.system.mcp.McpToolListFilter(jwtService));
        registration.addUrlPatterns("/mcp", "/mcp/*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
        return registration;
    }

    /**
     * 请求链路追踪过滤器:每个入站请求生成/复用 traceId 并写入 MDC + request attribute。
     *
     * <p>order 紧随 McpToolListFilter(HIGHEST_PRECEDENCE) 之后:保证业务处理、
     * 审计落库前 MDC 已就绪;同时 /mcp 工具回调入站(ls-quickstart 带 X-Trace-Id)
     * 也能被本过滤器捕获,使工具审计记录关联到同一 traceId。
     */
    @Bean
    public FilterRegistrationBean<com.ds.system.web.TraceIdFilter> traceIdFilter() {
        FilterRegistrationBean<com.ds.system.web.TraceIdFilter> registration =
                new FilterRegistrationBean<>(new com.ds.system.web.TraceIdFilter());
        registration.addUrlPatterns("/*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 1);
        return registration;
    }
}
