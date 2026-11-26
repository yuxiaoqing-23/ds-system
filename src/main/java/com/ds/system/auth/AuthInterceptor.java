package com.ds.system.auth;

import com.ds.system.model.UserContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * JWT 登录拦截器:校验 /api/** 与 /mcp 的 Bearer token,解析出当前用户。
 *
 * <p>对齐 Python 版 app.auth.dependencies.get_current_user:
 * 头缺失 / 非 Bearer 格式 / token 无效或过期 / 用户已删除 → 401,
 * 响应体为 {@code {"detail": "..."}},并带 WWW-Authenticate: Bearer 头。
 *
 * <p>用户上下文改为 ThreadLocal({@link UserContextHolder})持有:
 * preHandle 校验通过后 set,afterCompletion 统一 clear——
 * Tomcat 线程池会复用线程,不清除会导致下一个请求读到上一个用户的身份(串号)。
 */
public class AuthInterceptor implements HandlerInterceptor {

    private static final String UNAUTHORIZED_MESSAGE = "缺少登录凭证,请先登录";

    private final JwtService jwtService;
    /** 仅用于写 {"detail": "..."} 小响应体,独立实例即可,无需共享容器 ObjectMapper。 */
    private final ObjectMapper objectMapper = new ObjectMapper();

    public AuthInterceptor(JwtService jwtService) {
        this.jwtService = jwtService;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws IOException {
        String authorization = request.getHeader("Authorization");
        String token = null;
        if (authorization != null && authorization.startsWith("Bearer ")) {
            token = authorization.substring("Bearer ".length()).trim();
        }

        UserContext user = null;
        String errorDetail = UNAUTHORIZED_MESSAGE;
        if (token != null && !token.isEmpty()) {
            try {
                user = jwtService.authenticate(token);
            } catch (JwtService.TokenError e) {
                errorDetail = e.getMessage();
            }
        }

        if (user == null) {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setContentType("application/json;charset=UTF-8");
            response.setHeader("WWW-Authenticate", "Bearer");
            response.getOutputStream().write(
                    objectMapper.writeValueAsString(java.util.Map.of("detail", errorDetail))
                            .getBytes(StandardCharsets.UTF_8));
            return false;
        }

        UserContextHolder.set(user);
        return true;
    }

    /** 请求处理完成(含异常路径)后清除线程用户,防线程池复用串号。 */
    @Override
    public void afterCompletion(
            HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        UserContextHolder.clear();
    }
}
