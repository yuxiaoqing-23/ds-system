package com.ds.system.data;

import com.ds.system.model.AuditLog;
import com.ds.system.model.EventType;
import com.ds.system.model.Status;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.stereotype.Repository;

/**
 * 审计日志存储:底层由 {@link AuditLogRepository}(H2/JPA) 持久化,重启不丢。
 *
 * <p>对外方法签名与改造前内存版保持一致(ToolAuditAspect / AuditController 调用点不变);
 * 排序与按维度过滤在内存完成(演示规模足够,避免复杂动态查询)。
 */
@Repository
public class AuditStore {

    private final AuditLogRepository repository;

    public AuditStore(AuditLogRepository repository) {
        this.repository = repository;
    }

    public AuditLog write(AuditLog record) {
        return repository.save(record);
    }

    public List<AuditLog> listAll() {
        return repository.findAll();
    }

    public List<AuditLog> listByUser(String userId) {
        return repository.findByUserId(userId);
    }

    public List<AuditLog> listByEvent(EventType eventType) {
        return repository.findByEventType(eventType);
    }

    public List<AuditLog> listByStatus(Status status) {
        return repository.findByStatus(status);
    }

    public List<AuditLog> listByTraceId(String traceId) {
        if (traceId == null || traceId.isBlank()) {
            return new ArrayList<>();
        }
        return repository.findByTraceId(traceId);
    }

    public AuditLog getById(String logId) {
        return repository.findById(logId).orElse(null);
    }

    /** 已出现过的工具名称(供审计列表筛选下拉,不含 null),按名称排序。 */
    public List<String> distinctToolNames() {
        Set<String> names = new TreeSet<>();
        for (AuditLog r : repository.findAll()) {
            if (r.getToolName() != null && !r.getToolName().isBlank()) {
                names.add(r.getToolName());
            }
        }
        return new ArrayList<>(names);
    }

    /** 按操作时间倒序(最新在前),列表接口用。 */
    public List<AuditLog> listAllOrderByTimeDesc() {
        List<AuditLog> list = repository.findAll();
        list.sort(Comparator.comparing(AuditLog::getOperationTime).reversed());
        return list;
    }

    /**
     * 按多维度组合过滤(用户ID / 工具名 / traceId),供列表接口复用。
     * 任一维度为空则不约束该项;维度过滤在内存完成(演示规模足够)。
     */
    public List<AuditLog> filter(String userId, String toolName, String traceId) {
        List<AuditLog> all = repository.findAll();
        List<AuditLog> out = new ArrayList<>();
        for (AuditLog r : all) {
            if (userId != null && !userId.isBlank() && !userId.equals(r.getUserId())) {
                continue;
            }
            if (toolName != null && !toolName.isBlank() && !toolName.equals(r.getToolName())) {
                continue;
            }
            if (traceId != null && !traceId.isBlank() && !traceId.equals(r.getTraceId())) {
                continue;
            }
            out.add(r);
        }
        return out;
    }
}
