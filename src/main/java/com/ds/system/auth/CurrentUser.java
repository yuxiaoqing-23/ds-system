package com.ds.system.auth;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 控制器方法参数注入当前登录用户(UserContext),等价于 Python 版
 * {@code Depends(get_current_user)}:由 AuthInterceptor 校验 JWT 后写入请求属性。
 */
@Target(ElementType.PARAMETER)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface CurrentUser {
}
