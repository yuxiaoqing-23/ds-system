package com.ds.system.auth;

import com.ds.system.model.UserContext;
import com.ds.system.model.UserRole;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * 管理员权限切面:拦截标注 {@link RequireAdmin} 的控制器(类级或方法级),
 * 非管理员直接 403,不进方法体。
 *
 * <p>为什么用 AOP 而不是在方法里 if 判断:权限是横切关注点,逐个方法写
 * 「取用户 → 判断角色 → 抛异常」既啰嗦又容易漏;声明式注解 + 切面一处覆盖。
 *
 * <p>用户来源:{@link UserContextHolder}(ThreadLocal)——AuthInterceptor 在
 * /api/** 上已校验 JWT 并绑定,控制器执行时必然可读;取不到说明链路被绕过,
 * 按无权限处理(拒绝)。
 *
 * <p>错误格式:抛 ResponseStatusException(FORBIDDEN),由
 * {@link com.ds.system.config.GlobalExceptionHandler} 转成统一的
 * {@code {"detail": "..."}},与 Python 版 FastAPI 行为一致。
 *
 * <p>切点写法:{@code @within || @annotation}——@within 匹配声明类上带注解的
 * 类型(类级声明),@annotation 匹配执行方法上带注解(方法级声明),两者取或。
 */
@Aspect
@Component
public class AdminOnlyAspect {

    private static final String DENIED_MESSAGE = "需要管理员权限,当前用户为普通用户(仅可查看数据)";

    @Around("@within(com.ds.system.auth.RequireAdmin) || @annotation(com.ds.system.auth.RequireAdmin)")
    public Object checkAdmin(ProceedingJoinPoint pjp) throws Throwable {
        UserContext user = UserContextHolder.get();
        if (user == null || !user.getRole().allows(UserRole.ADMIN)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, DENIED_MESSAGE);
        }
        return pjp.proceed();
    }
}
