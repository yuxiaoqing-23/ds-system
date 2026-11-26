package com.ds.system.config;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 集中配置:启动时从项目根 .env 读取(对齐 Python 版 app.config.settings)。
 *
 * <p>约定(与 Python 版一致):
 * <ul>
 *   <li>.env 是本项目配置的唯一权威,优先于系统预置同名环境变量(override 语义);</li>
 *   <li>各字符串配置统一 trim(),防 .env 解析留下尾随空格;</li>
 *   <li>大模型配置不在此处:智能体循环在 ls-quickstart,模型调用由其负责,
 *       本项目只配智能体服务地址与服务间共享密钥(AGENT_SERVICE_*)。</li>
 * </ul>
 */
public final class AppSettings {

    private static final Logger log = LoggerFactory.getLogger(AppSettings.class);

    private static final AppSettings INSTANCE = new AppSettings();

    // ===== 智能体服务(ls-quickstart app/out 出口层)=====
    private final String agentServiceBaseUrl;
    private final String agentServiceToken;
    private final double agentServiceTimeoutSeconds;

    // ===== 高价退货人工审核(异步待办,见 agentout/ReviewTimeoutScheduler)=====
    // 超时扫描间隔(秒):每轮扫一遍 PENDING 且 timeoutAt 已过的待办,
    // 走 /resume(timeout) 兜底。超时时长本身在 ls-quickstart 侧配置
    // (HUMAN_REVIEW_TIMEOUT_SECONDS,默认 1800s),经 interrupt 载荷透传。
    private final long reviewTimeoutScanSeconds;

    // ===== JWT 登录鉴权 =====
    private final String jwtSecret;
    private final String jwtAlgorithm = "HS256";
    private final int jwtExpireMinutes;

    private AppSettings() {
        Map<String, String> dotenv = loadDotenv();

        this.agentServiceBaseUrl = get(dotenv, "AGENT_SERVICE_BASE_URL", "http://localhost:8000");
        this.agentServiceToken = get(dotenv, "AGENT_SERVICE_TOKEN", "");
        this.agentServiceTimeoutSeconds =
                parseDouble(get(dotenv, "AGENT_SERVICE_TIMEOUT_SECONDS", "300"), 300.0);
        this.reviewTimeoutScanSeconds =
                parseLong(get(dotenv, "REVIEW_TIMEOUT_SCAN_SECONDS", "60"), 60L);
        this.jwtSecret = get(dotenv, "JWT_SECRET", "");
        this.jwtExpireMinutes = parseInt(get(dotenv, "JWT_EXPIRE_MINUTES", "120"), 120);

        if (agentServiceBaseUrl.isBlank()) {
            log.warn("[配置] AGENT_SERVICE_BASE_URL 未配置,智能体对话不可用;"
                    + "订单/售后单/审计日志接口不受影响。请参考 .env.example 创建 .env");
        }
        if (agentServiceToken.isBlank()) {
            log.warn("[配置] AGENT_SERVICE_TOKEN 未配置,调用 ls-quickstart 出口层会被拒绝(401);"
                    + "请与 ls-quickstart 的 .env 配成同值");
        }
        if (jwtSecret.isBlank()) {
            log.warn("[配置] JWT_SECRET 未配置,登录签发将使用内置开发默认值(生产必须更换)");
        }
        log.info("[配置] 加载完成 | agent_service_base_url={} | agent_service_timeout={}s | "
                        + "jwt_expire_minutes={}",
                agentServiceBaseUrl, agentServiceTimeoutSeconds, jwtExpireMinutes);
    }

    public static AppSettings get() {
        return INSTANCE;
    }

    /**
     * 读取项目根目录 .env(按行解析,跳过注释/空行,不支持行内注释)。
     *
     * <p>定位策略:先看 user.dir(约定从项目根启动);找不到则沿目录树向上找,
     * 兼容「从 target/ 或任意子目录启动 jar」的场景(踩过:jar 从其他工作目录
     * 启动导致 .env 静默丢失,AGENT_SERVICE_TOKEN 回落空值,ls-quickstart 401)。
     * 还支持显式指定 DS_ENV_PATH 环境变量(绝对路径,优先级最高)。
     */
    private static Map<String, String> loadDotenv() {
        Map<String, String> map = new LinkedHashMap<>();
        Path envPath = resolveEnvPath();
        if (envPath == null) {
            log.info("[配置] 未找到 .env(从 {} 向上),全部使用默认值/系统环境变量",
                    Paths.get("").toAbsolutePath());
            return map;
        }
        try {
            for (String line : Files.readAllLines(envPath, StandardCharsets.UTF_8)) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                    continue;
                }
                int eq = trimmed.indexOf('=');
                if (eq <= 0) {
                    continue;
                }
                String key = trimmed.substring(0, eq).trim();
                String value = trimmed.substring(eq + 1).trim();
                // 去掉成对包裹的引号
                if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
                    value = value.substring(1, value.length() - 1);
                }
                map.put(key, value);
            }
            log.info("[配置] 已加载 .env: {} 个配置项", map.size());
        } catch (IOException e) {
            throw new UncheckedIOException("读取 .env 失败: " + envPath.toAbsolutePath(), e);
        }
        return map;
    }

    /**
     * 定位 .env:DS_ENV_PATH(绝对路径,最高优先)→ user.dir/.env →
     * 从 user.dir 逐级向上查找(最多 5 层,覆盖从子目录/target/ 启动的场景)。
     */
    private static Path resolveEnvPath() {
        String explicit = System.getenv("DS_ENV_PATH");
        if (explicit != null && !explicit.isBlank()) {
            Path p = Paths.get(explicit.trim());
            if (Files.isRegularFile(p)) {
                return p;
            }
            log.warn("[配置] DS_ENV_PATH 指向的文件不存在: {}", explicit);
        }
        Path dir = Paths.get(System.getProperty("user.dir")).toAbsolutePath();
        for (int i = 0; i < 5 && dir != null; i++) {
            Path candidate = dir.resolve(".env");
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
            dir = dir.getParent();
        }
        return null;
    }

    /** .env 优先,系统环境变量兜底;统一 trim。 */
    private static String get(Map<String, String> dotenv, String key, String defaultValue) {
        String value = dotenv.getOrDefault(key, System.getenv(key));
        if (value == null || value.isBlank()) {
            return defaultValue == null ? "" : defaultValue.trim();
        }
        return value.trim();
    }

    private static int parseInt(String value, int fallback) {
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            log.warn("[配置] 整数解析失败,使用默认值: {} -> {}", value, fallback);
            return fallback;
        }
    }

    private static double parseDouble(String value, double fallback) {
        try {
            return Double.parseDouble(value.trim());
        } catch (NumberFormatException e) {
            log.warn("[配置] 小数解析失败,使用默认值: {} -> {}", value, fallback);
            return fallback;
        }
    }

    private static long parseLong(String value, long fallback) {
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            log.warn("[配置] 长整数解析失败,使用默认值: {} -> {}", value, fallback);
            return fallback;
        }
    }

    public String getAgentServiceBaseUrl() {
        return agentServiceBaseUrl;
    }

    public String getAgentServiceToken() {
        return agentServiceToken;
    }

    public double getAgentServiceTimeoutSeconds() {
        return agentServiceTimeoutSeconds;
    }

    public long getReviewTimeoutScanSeconds() {
        return reviewTimeoutScanSeconds;
    }

    public String getJwtSecret() {
        return jwtSecret;
    }

    public String getJwtAlgorithm() {
        return jwtAlgorithm;
    }

    public int getJwtExpireMinutes() {
        return jwtExpireMinutes;
    }
}
