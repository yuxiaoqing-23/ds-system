package com.ds.system.auth;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 管理员权限声明:标注在控制器类(整类仅管理员)或方法(单个接口仅管理员)上,
 * 由 {@link AdminOnlyAspect} 横切拦截——当前用户( {@link UserContextHolder} )
 * 不是管理员时抛 403(响应体仍是统一的 {"detail": ...} 格式)。
 *
 * <p>典型用法:
 * <ul>
 *   <li>类级:{@code @RequireAdmin} + {@code @RequestMapping("/api/users")}
 *       ——用户管理整模块仅管理员;</li>
 *   <li>方法级:订单/售后单的两个 PUT(编辑)接口——普通用户只读,
 *       写操作必须管理员。</li>
 * </ul>
 */
@Target({ElementType.TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface RequireAdmin {
}
