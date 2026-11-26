package com.ds.system.data;

import com.ds.system.model.ReviewNotification;
import com.ds.system.model.ReviewStatus;
import java.time.Instant;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * 高价退货人工审核待办 JPA 仓储(2026-11-05 由内存 Map 迁入,支撑重启恢复)。
 *
 * <p>派生查询覆盖待办生命周期各环节:
 * <ul>
 *   <li>{@link #findByOrderIdAndStatus}:create 的幂等键——同一订单同时只允许
 *       一条 PENDING(模型重复提交 / 审核期顾客又发消息都不能重复建待办);</li>
 *   <li>{@link #findExpiredPending}:定时扫描捞超时待办(status + timeoutAt 联合索引);</li>
 *   <li>{@link #transitionIfPending} / {@link #claimTimeoutIfPending}:
 *       **原子状态转换**(@Modifying UPDATE ... WHERE status = PENDING,
 *       返回受影响行数)——管理员点击与定时扫描单赢家,与旧内存版
 *       synchronized decide/claimTimeout 的语义等价,且跨实例/跨重启成立;</li>
 *   <li>{@link #findAllIds}:ID 生成(RN2026xxxx 顺序号取 max+1)。</li>
 * </ul>
 *
 * <p>列表/详情走 findAll 派生查询,排序在 SQL 侧完成(演示规模足够,
 * 与 AuditLogRepository 的组织方式一致)。
 */
@Repository
public interface ReviewNotificationRepository extends JpaRepository<ReviewNotification, String> {

    /** 全部待办,按提交时间倒序(管理页列表用)。 */
    List<ReviewNotification> findAllByOrderByCreatedAtDesc();

    /** 某顾客的待办,按提交时间倒序(顾客端"我的审核"轮询用)。 */
    List<ReviewNotification> findByApplicantIdOrderByCreatedAtDesc(String applicantId);

    /** 幂等键:某订单当前是否有 PENDING 待办。 */
    List<ReviewNotification> findByOrderIdAndStatus(String orderId, ReviewStatus status);

    /** 已超时但仍 PENDING 的待办(timeoutAt 早于 now),按提交时间升序(先到先处理)。 */
    @Query("select n from ReviewNotification n "
            + "where n.status = :status and n.timeoutAt < :now order by n.createdAt asc")
    List<ReviewNotification> findExpiredPending(
            @Param("status") ReviewStatus status, @Param("now") Instant now);

    /**
     * 管理员决策(通过/拒绝)的原子转换:仅 PENDING 可决策。
     *
     * @return 受影响行数:1=本次决策生效(单赢家);0=待办不存在或已被处理
     *         (并发点击 / 已被定时扫描判超时)
     *
     * <p>必须带 {@link Transactional}:@Modifying 更新无事务时 Hibernate 抛
     * {@code IllegalStateException("Executing an update/delete query")}
     * (Spring 翻译成 InvalidDataAccessApiUsageException → 500)。
     * 本项目调用方(ReviewNotificationStore.decide / ReviewTimeoutScheduler)
     * 均无事务上下文,故在 Repository 方法上声明(SimpleJpaRepository 的
     * save 自带事务,但 @Query 更新不继承)。
     */
    @Transactional
    @Modifying
    @Query("update ReviewNotification n set n.status = :to, n.decidedBy = :adminId, "
            + "n.decidedAt = :now, n.decisionRemark = :remark "
            + "where n.id = :id and n.status = :from")
    int transitionIfPending(
            @Param("id") String id,
            @Param("from") ReviewStatus from,
            @Param("to") ReviewStatus to,
            @Param("adminId") String adminId,
            @Param("now") Instant now,
            @Param("remark") String remark);

    /**
     * 定时扫描领取超时待办(PENDING → TIMEOUT 原子转换)。
     *
     * @return 1=本次领取成功(单赢家,由调用方负责调 /resume 兜底);
     *         0=已被管理员处理(竞态落败,直接跳过)
     *
     * <p>同 {@link #transitionIfPending}:@Modifying 更新必须显式事务。
     */
    @Transactional
    @Modifying
    @Query("update ReviewNotification n set n.status = :to, n.decidedAt = :now "
            + "where n.id = :id and n.status = :from")
    int claimIfPending(
            @Param("id") String id,
            @Param("from") ReviewStatus from,
            @Param("to") ReviewStatus to,
            @Param("now") Instant now);

    /** 全部待办 ID(ID 顺序号生成用)。 */
    @Query("select n.id from ReviewNotification n")
    List<String> findAllIds();
}
