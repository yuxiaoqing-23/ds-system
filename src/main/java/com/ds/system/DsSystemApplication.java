package com.ds.system;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.EnableAspectJAutoProxy;

/**
 * ds-system 应用入口。
 *
 * <p>对应 Python 版 ls-quickstart 的 app.main:app(uvicorn 启动):
 * 挂载 routers(auth / agent / audit / orders)、静态前端页(/ 与 /static)、健康检查。
 *
 * <p>启动:java -jar target/ds-system-0.1.0.jar  (默认端口 8080)
 *
 * <p>@EnableAspectJAutoProxy:显式启用自动代理,保证自动代理创建器先于
 * spring-ai 的 MCP 注解扫描 BPP 注册——扫描器拿到的才是 DsMcpTools 的
 * 代理对象,ToolAuditAspect(@McpTool 拦截)才能生效(详见切面类注释)。
 */
@EnableAspectJAutoProxy
@SpringBootApplication
public class DsSystemApplication {

    public static void main(String[] args) {
        SpringApplication.run(DsSystemApplication.class, args);
    }
}
