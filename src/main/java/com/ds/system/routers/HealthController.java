package com.ds.system.routers;

import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 健康检查(对齐 Python 版 GET /api/health),未登录放行(见 AppConfig 拦截器排除路径)。
 * 前端/运维可用于探活:{"status": "ok"}。
 */
@RestController
public class HealthController {

    @GetMapping("/api/health")
    public Map<String, String> health() {
        return Map.of("status", "ok");
    }
}
