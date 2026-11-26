package com.ds.system.data;

import com.ds.system.model.AuditLog;
import com.ds.system.model.EventType;
import com.ds.system.model.Status;
import java.time.Instant;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

/**
 * 审计日志 JPA 仓储(替代原内存 AuditStore 的 List 存储)。
 *
 * <p>派生查询覆盖统计看板与 traceId 搜索所需的过滤维度;列表/详情走
 * findAll / findById;排序与聚合在 AuditStore 内内存完成(演示规模足够)。
 */
@Repository
public interface AuditLogRepository extends JpaRepository<AuditLog, String> {

    List<AuditLog> findByOperationTimeBetween(Instant start, Instant end);

    List<AuditLog> findByEventType(EventType eventType);

    List<AuditLog> findByTraceId(String traceId);

    List<AuditLog> findByUserId(String userId);

    List<AuditLog> findByToolName(String toolName);

    List<AuditLog> findByStatus(Status status);

    long countByEventTypeAndStatus(EventType eventType, Status status);
}
