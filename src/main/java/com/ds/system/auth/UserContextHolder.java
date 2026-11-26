package com.ds.system.auth;

import com.ds.system.model.UserContext;

/**
 * 当前登录用户的线程上下文持有者(ThreadLocal)。
 *
 * <p>替代原来的「request.setAttribute("currentUser", user) + RequestContextHolder
 * 取属性」链路:用户身份随请求线程流动,工具层(MCP @McpTool 方法)与
 * 控制器参数解析({@link CurrentUserArgumentResolver})都从这里现取,
 * 不必再绕 HttpServletRequest。
 *
 * <p><b>清理约定(防串号,必须遵守)</b>:Tomcat 等工作池线程会复用,
 * 只 set 不 clear 会让下一个请求在同一线程读到上一个用户的身份。
 * 因此由 {@link AuthInterceptor} 成对管理:
 * <ul>
 *   <li>preHandle 校验通过 → {@code UserContextHolder.set(user)};</li>
 *   <li>afterCompletion(含异常路径,Spring 保证调用)→ {@code UserContextHolder.clear()}。</li>
 * </ul>
 * preHandle 返回 false(401)时不会调 afterCompletion,但那时并未 set,无泄漏。
 *
 * <p>适用前提:spring-ai MCP WebMVC 传输在同一 Servlet 请求线程内同步执行
 * 工具调用,ThreadLocal 可被工具方法直接读到;MCP 会话本身不跨请求持有。
 */
public final class UserContextHolder {

    private static final ThreadLocal<UserContext> HOLDER = new ThreadLocal<>();

    private UserContextHolder() {
    }

    /** 绑定当前请求线程的用户(拦截器校验通过后调用)。 */
    public static void set(UserContext user) {
        HOLDER.set(user);
    }

    /** 取当前线程用户;非 HTTP 上下文或未绑定时返回 null。 */
    public static UserContext get() {
        return HOLDER.get();
    }

    /** 清除当前线程的用户引用(拦截器 afterCompletion 调用,必须成对)。 */
    public static void clear() {
        HOLDER.remove();
    }
}
