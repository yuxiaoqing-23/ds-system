package com.ds.system.data;

import com.ds.system.model.ReviewNotification;
import com.ds.system.model.ReviewStatus;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * 高价退货人工审核待办存储(2026-11-05 起由 JPA 仓储支撑,替代原内存 Map)。
 *
 * <ul>
 *   <li>create:interrupt 载荷落库;**幂等**——同一订单已有 PENDING 待办时
 *       返回现有那条(模型重复提交 / 审核期顾客又发消息都会再次收到 interrupt,
 *       不能重复建待办);</li>
 *   <li>decide:管理员通过/拒绝,**原子**——仅 PENDING 可决策,与定时扫描的
 *       claimTimeout 互斥(单赢家,杜绝"管理员刚点完就被扫描判超时");
 *       原子性由 Repository 的 @Modifying 条件更新保证(跨重启/跨实例成立);</li>
 *   <li>claimTimeout:定时扫描领取超时待办(PENDING → TIMEOUT 原子转换);</li>
 *   <li>revertToPending:resume 调用失败时改回 PENDING 重试(自愈);</li>
 *   <li>markResult:/resume 跑完后的最终回复落库。</li>
 * </ul>
 *
 * <p>公开 API 与内存版完全一致:ReviewResumeService /
 * ReviewNotificationController / ReviewTimeoutScheduler 零改动。
 *
 * <p>线程安全说明:不再需要类级 synchronized——并发安全交给数据库
 * (条件更新的行锁);本类各方法都是"读-条件更新-读回"的短事务,
 * 无跨方法的共享可变状态(顺序号生成见 nextId)。
 */
// 注意:用 @Component 而非 @Repository——本类是存储门面(带业务校验),
// @Repository 会被 Spring Data 的 PersistenceExceptionTranslationInterceptor 代理,
// 把业务异常(IllegalArgumentException/IllegalStateException)翻译成
// InvalidDataAccessApiUsageException,导致 GlobalExceptionHandler 的 400 规则失效→500。
@Component
public class ReviewNotificationStore {

    private final ReviewNotificationRepository repository;

    public ReviewNotificationStore(ReviewNotificationRepository repository) {
        this.repository = repository;
    }

    /**
     * 下一个待办 ID:现有最大数字后缀 + 1(RN2026%04d 格式,重启后从库里恢复
     * 序号基线,不会与历史 ID 撞)。
     */
    private synchronized String nextId() {
        long max = 0;
        for (String id : repository.findAllIds()) {
            // 形如 RN20260012:去掉前缀取数字段
            int idx = id.indexOf("RN");
            String digits = idx >= 0 ? id.substring(idx + 2) : id;
            try {
                max = Math.max(max, Long.parseLong(digits));
            } catch (NumberFormatException ignored) {
                // 非数字 ID 跳过(演示数据不会出现)
            }
        }
        return String.format("RN2026%04d", max + 1);
    }

    /**
     * 落一条待办(幂等:同订单已有 PENDING 则返回现有)。
     *
     * @param timeoutSeconds ls 载荷里的超时时长(默认 1800s = 30 分钟)
     */
    public ReviewNotification create(String orderId,
                                      String itemId,
                                      String productName,
                                      Double refundAmount,
                                      Double threshold,
                                      String returnReason,
                                      String refundMethod,
                                      String applicantId,
                                      String applicantName,
                                      String sessionId,
                                      String interruptId,
                                      String description,
                                      long timeoutSeconds) {
        List<ReviewNotification> pending =
                repository.findByOrderIdAndStatus(orderId, ReviewStatus.PENDING);
        if (!pending.isEmpty()) {
            return pending.get(0);
        }
        ReviewNotification n = new ReviewNotification();
        n.setId(nextId());
        n.setOrderId(orderId);
        n.setItemId(itemId);
        n.setProductName(productName);
        n.setRefundAmount(refundAmount);
        n.setThreshold(threshold);
        n.setReturnReason(returnReason);
        n.setRefundMethod(refundMethod);
        n.setApplicantId(applicantId);
        n.setApplicantName(applicantName);
        n.setSessionId(sessionId);
        n.setInterruptId(interruptId);
        n.setDescription(description);
        n.setStatus(ReviewStatus.PENDING);
        Instant now = Instant.now();
        n.setCreatedAt(now);
        n.setTimeoutAt(now.plusSeconds(timeoutSeconds > 0 ? timeoutSeconds : 1800));
        return repository.save(n);
    }

    public ReviewNotification get(String id) {
        return repository.findById(id).orElse(null);
    }

    /** 全部待办,按提交时间倒序(管理页列表用)。 */
    public List<ReviewNotification> listAll() {
        return repository.findAllByOrderByCreatedAtDesc();
    }

    /** 某顾客的待办,按提交时间倒序(顾客端"我的审核"轮询用)。 */
    public List<ReviewNotification> listByApplicant(String userId) {
        return repository.findByApplicantIdOrderByCreatedAtDesc(userId);
    }

    /**
     * 管理员决策(通过/拒绝),原子转换:仅 PENDING 可决策。
     *
     * @return 更新后的待办
     * @throws ReviewStateException 待办不存在 / 已被处理(并发或超时单赢家)
     */
    public ReviewNotification decide(String id, boolean approve, String remark,
                                      String adminId) {
        Optional<ReviewNotification> found = repository.findById(id);
        if (found.isEmpty()) {
            throw new ReviewStateException("审核待办不存在: " + id);
        }
        Instant now = Instant.now();
        int updated = repository.transitionIfPending(
                id,
                ReviewStatus.PENDING,
                approve ? ReviewStatus.APPROVED : ReviewStatus.REJECTED,
                adminId,
                now,
                remark == null || remark.isBlank() ? null : remark.trim());
        if (updated == 0) {
            // 竞态落败:被并发点击/定时扫描抢先——按当前状态给出可读错误
            ReviewStatus current = repository.findById(id)
                    .map(ReviewNotification::getStatus).orElse(null);
            throw new ReviewStateException(String.format(
                    "该审核待办已被处理(当前状态:%s),不能重复审核",
                    current == null ? "已删除" : current.value));
        }
        return repository.findById(id).orElse(found.get());
    }

    /**
     * 定时扫描领取超时待办(PENDING → TIMEOUT 原子转换)。
     *
     * @return true=本次领取成功(单赢家,由调用方负责调 /resume 兜底);
     *         false=已被管理员处理(竞态落败,直接跳过)
     */
    public boolean claimTimeout(String id) {
        return repository.claimIfPending(
                id, ReviewStatus.PENDING, ReviewStatus.TIMEOUT, Instant.now()) == 1;
    }

    /** 已超时但仍 PENDING 的待办(timeoutAt 早于 now)。 */
    public List<ReviewNotification> findExpiredPending() {
        return repository.findExpiredPending(ReviewStatus.PENDING, Instant.now());
    }

    /** resume 调用失败:改回 PENDING 重试(清掉决策痕迹,超时时间顺延一个周期)。 */
    public void revertToPending(String id) {
        Optional<ReviewNotification> found = repository.findById(id);
        if (found.isEmpty() || found.get().getStatus() == ReviewStatus.PENDING) {
            return;
        }
        ReviewNotification n = found.get();
        n.setStatus(ReviewStatus.PENDING);
        n.setDecisionRemark(null);
        n.setDecidedBy(null);
        n.setDecidedAt(null);
        n.setTimeoutAt(Instant.now().plusSeconds(1800));
        repository.save(n);
    }

    /** /resume 跑完后的最终回复落库(顾客端渲染)。 */
    public void markResult(String id, String resultText) {
        Optional<ReviewNotification> found = repository.findById(id);
        if (found.isPresent()) {
            ReviewNotification n = found.get();
            n.setResultText(resultText);
            repository.save(n);
        }
    }

    /** 清空(测试用)。 */
    public void resetStore() {
        repository.deleteAll();
    }

    /** 待办状态不允许当前操作(数据层)→ 控制器转 400。 */
    public static class ReviewStateException extends RuntimeException {
        public ReviewStateException(String message) {
            super(message);
        }
    }
}
