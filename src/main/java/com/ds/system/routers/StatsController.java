package com.ds.system.routers;

import com.ds.system.auth.RequireAdmin;
import com.ds.system.data.AuditLogRepository;
import com.ds.system.model.AuditLog;
import com.ds.system.model.EventType;
import com.ds.system.model.Status;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 统计看板聚合接口(仅管理员,@RequireAdmin + AdminOnlyAspect 兜底)。
 *
 * <p>数据全部来自持久化的审计日志(H2/JPA),跨重启累积,因此"每日 Token 趋势"
 * 才有意义。聚合在内存完成(演示规模足够)。
 *
 * <p>四类指标:
 * <ul>
 *   <li>dailyTokenTrend:按天的 Token 消耗趋势(模型事件汇总);</li>
 *   <li>userTokenRanking:用户 Token 消耗排名(Top20,按 userId 聚合);</li>
 *   <li>modelLatency:模型调用延迟 P50 / P95 / P99(毫秒);</li>
 *   <li>toolSuccessRate:工具调用成功率(总数 / 成功 / 失败 / 率)。</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/audit")
@RequireAdmin
public class StatsController {

    private final AuditLogRepository repository;

    public StatsController(AuditLogRepository repository) {
        this.repository = repository;
    }

    @GetMapping("/stats")
    public StatsResponse stats(@RequestParam(value = "days", defaultValue = "30") int days) {
        if (days < 1) {
            days = 1;
        }
        if (days > 365) {
            days = 365;
        }
        Instant start = Instant.now().minus(java.time.Duration.ofDays(days));
        List<AuditLog> window = repository.findByOperationTimeBetween(start, Instant.now());

        List<AuditLog> modelEvents = new ArrayList<>();
        List<AuditLog> toolEvents = new ArrayList<>();
        for (AuditLog r : window) {
            if (r.getEventType() == EventType.MODEL) {
                modelEvents.add(r);
            } else if (r.getEventType() == EventType.TOOL) {
                toolEvents.add(r);
            }
        }

        return new StatsResponse(
                dailyTokenTrend(modelEvents),
                userTokenRanking(modelEvents),
                modelLatency(modelEvents),
                toolSuccessRate(toolEvents));
    }

    /** 按天聚合模型 Token 消耗(输入 / 输出 / 合计),按日期升序。 */
    private List<DailyToken> dailyTokenTrend(List<AuditLog> modelEvents) {
        // TreeMap 保证日期有序
        Map<String, DailyToken> byDay = new TreeMap<>();
        for (AuditLog r : modelEvents) {
            if (r.getTokenUsage() == null) {
                continue;
            }
            String day = LocalDate.ofInstant(r.getOperationTime(), ZoneOffset.UTC).toString();
            DailyToken d = byDay.computeIfAbsent(day, k -> new DailyToken(k, 0, 0, 0));
            d.promptTokens += nz(r.getTokenUsage().getPromptTokens());
            d.completionTokens += nz(r.getTokenUsage().getCompletionTokens());
            d.totalTokens += nz(r.getTokenUsage().getTotalTokens());
        }
        return new ArrayList<>(byDay.values());
    }

    /** 按用户聚合模型 Token 消耗,降序取 Top20。 */
    private List<UserToken> userTokenRanking(List<AuditLog> modelEvents) {
        Map<String, UserToken> byUser = new LinkedHashMap<>();
        for (AuditLog r : modelEvents) {
            if (r.getTokenUsage() == null || r.getUserId() == null) {
                continue;
            }
            UserToken u = byUser.computeIfAbsent(r.getUserId(),
                    k -> new UserToken(k, r.getUserName(), 0));
            u.totalTokens += nz(r.getTokenUsage().getTotalTokens());
        }
        List<UserToken> list = new ArrayList<>(byUser.values());
        list.sort(Comparator.comparingInt(UserToken::getTotalTokens).reversed());
        return list.size() > 20 ? list.subList(0, 20) : list;
    }

    /** 模型调用延迟分位数(P50 / P95 / P99)。 */
    private ModelLatency modelLatency(List<AuditLog> modelEvents) {
        List<Integer> lat = new ArrayList<>();
        for (AuditLog r : modelEvents) {
            if (r.getLatencyMs() != null) {
                lat.add(r.getLatencyMs());
            }
        }
        lat.sort(Integer::compareTo);
        return new ModelLatency(
                percentile(lat, 0.50), percentile(lat, 0.95), percentile(lat, 0.99), lat.size());
    }

    /** 工具调用成功率(总数 / 成功 / 失败 / 成功率)。 */
    private ToolSuccessRate toolSuccessRate(List<AuditLog> toolEvents) {
        long total = toolEvents.size();
        long success = 0;
        for (AuditLog r : toolEvents) {
            if (r.getStatus() == Status.SUCCESS) {
                success++;
            }
        }
        long failed = total - success;
        double rate = total == 0 ? 0.0 : (double) success / total * 100.0;
        return new ToolSuccessRate(total, success, failed, Math.round(rate * 100.0) / 100.0);
    }

    private static int nz(Integer v) {
        return v == null ? 0 : v;
    }

    /** 分位数:列表升序,index = ceil(p*n)-1 并钳制;空列表返回 null。 */
    private static Integer percentile(List<Integer> sorted, double p) {
        if (sorted.isEmpty()) {
            return null;
        }
        int idx = (int) Math.ceil(p * sorted.size()) - 1;
        if (idx < 0) {
            idx = 0;
        }
        if (idx >= sorted.size()) {
            idx = sorted.size() - 1;
        }
        return sorted.get(idx);
    }

    // ---------------- 响应 DTO ----------------

    public static class StatsResponse {
        public List<DailyToken> dailyTokenTrend;
        public List<UserToken> userTokenRanking;
        public ModelLatency modelLatency;
        public ToolSuccessRate toolSuccessRate;

        public StatsResponse(List<DailyToken> dailyTokenTrend, List<UserToken> userTokenRanking,
                             ModelLatency modelLatency, ToolSuccessRate toolSuccessRate) {
            this.dailyTokenTrend = dailyTokenTrend;
            this.userTokenRanking = userTokenRanking;
            this.modelLatency = modelLatency;
            this.toolSuccessRate = toolSuccessRate;
        }
    }

    public static class DailyToken {
        public String date;
        public int promptTokens;
        public int completionTokens;
        public int totalTokens;

        public DailyToken(String date, int promptTokens, int completionTokens, int totalTokens) {
            this.date = date;
            this.promptTokens = promptTokens;
            this.completionTokens = completionTokens;
            this.totalTokens = totalTokens;
        }
    }

    public static class UserToken {
        public String userId;
        public String userName;
        public int totalTokens;

        public UserToken(String userId, String userName, int totalTokens) {
            this.userId = userId;
            this.userName = userName;
            this.totalTokens = totalTokens;
        }

        public int getTotalTokens() {
            return totalTokens;
        }
    }

    public static class ModelLatency {
        public Integer p50;
        public Integer p95;
        public Integer p99;
        public int sampleSize;

        public ModelLatency(Integer p50, Integer p95, Integer p99, int sampleSize) {
            this.p50 = p50;
            this.p95 = p95;
            this.p99 = p99;
            this.sampleSize = sampleSize;
        }
    }

    public static class ToolSuccessRate {
        public long total;
        public long success;
        public long failed;
        public double successRate;

        public ToolSuccessRate(long total, long success, long failed, double successRate) {
            this.total = total;
            this.success = success;
            this.failed = failed;
            this.successRate = successRate;
        }
    }
}
