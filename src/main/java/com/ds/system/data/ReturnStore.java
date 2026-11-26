package com.ds.system.data;

import com.ds.system.memo.MemoEventPublisher;
import com.ds.system.model.ReturnApplication;
import com.ds.system.model.ReturnStatus;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 售后单存储(2026-11-10 起由 JPA 仓储支撑,替代原内存 ConcurrentHashMap)。
 *
 * <ul>
 *   <li>createApplication:提交退货申请时落库(先过 check_return_rules 规则再提交);</li>
 *   <li>hasPending:同一订单商品行存在「待审核/审核通过」的售后单时返回它,防止重复提交;</li>
 *   <li>updateReturnStatus:修改售后单状态,终态(审核通过/已拒绝)不可再改(状态机防回退);</li>
 *   <li>listAllReturns:全部售后单(售后单管理列表用,按提交时间倒序)。</li>
 * </ul>
 *
 * <p>2026-11-10 长期记忆改造:状态机删掉「已退款」,**审核通过即为终态**。
 * 每当售后单到达「审核通过」(含 VIP 建单时初始即审核通过,以及管理员审核
 * 待审核单转入),发布一次退货终态事件给 ls-quickstart 写 ``_stats`` / 升格。
 * 回调是异步 fire-and-forget,失败只告警、绝不阻塞售后单主流程;按
 * ``application_no`` 的幂等由 Python 侧 ``_counted`` 保证。
 *
 * <p>公开 API 与内存版完全一致(ReturnTools / OrderController /
 * GlobalExceptionHandler 零改动),仅内部换成 repository。
 *
 * <p><b>必须显式 repository.save()</b>:open-in-view=false 且本类无事务边界,
 * 只改实体字段不会自动 flush,状态修改必须 save 才能真正持久化。
 */
// 注意:用 @Component 而非 @Repository——本类是存储门面(带业务校验),
// @Repository 会被 Spring Data 的 PersistenceExceptionTranslationInterceptor 代理,
// 把业务异常(IllegalArgumentException/IllegalStateException)翻译成
// InvalidDataAccessApiUsageException,导致 GlobalExceptionHandler 的 400 规则失效→500。
@Component
public class ReturnStore {

    /** 终态(2026-11-10):审核通过 / 已拒绝——到达后不允许再改。 */
    private static final List<ReturnStatus> TERMINAL_STATUSES =
            List.of(ReturnStatus.APPROVED, ReturnStatus.REJECTED);

    /**
     * 「占用态」:待审核 / 审核通过(hasPending 的去重口径)。
     * 审核通过虽已是终态,但同一商品行已退过货,仍要防重复提交。
     */
    private static final List<ReturnStatus> ACTIVE_STATUSES =
            List.of(ReturnStatus.PENDING_REVIEW, ReturnStatus.APPROVED);

    private final ReturnRepository repository;

    /** 可选注入:单元测试直接 new ReturnStore(repository) 时回调静默跳过。 */
    @Autowired(required = false)
    private MemoEventPublisher memoEvents;

    public ReturnStore(ReturnRepository repository) {
        this.repository = repository;
    }

    /**
     * 下一个售后单号:库里最大单号 + 1(RA + 8 位数字,如 RA20260001 → RA20260002)。
     *
     * <p>与内存版 seq 不同,序号基线从库里恢复,重启后不会与历史单号撞主键。
     * synchronized 与 createApplication 共用同一把锁,避免单 JVM 内并发建单拿到同一个号。
     */
    private synchronized String nextNo() {
        long max = 20260000L;
        for (String no : repository.findAllApplicationNos()) {
            String digits = no.startsWith("RA") ? no.substring(2) : no;
            try {
                max = Math.max(max, Long.parseLong(digits));
            } catch (NumberFormatException ignored) {
                // 非数字单号跳过(演示数据不会出现)
            }
        }
        return "RA" + (max + 1);
    }

    /** 创建售后单(状态默认"待审核"),返回带单号的完整记录。 */
    public ReturnApplication createApplication(String orderNo,
                                                String buyerId,
                                                String itemId,
                                                String productName,
                                                String reason,
                                                String refundMethod,
                                                double refundAmount) {
        return createApplication(orderNo, buyerId, itemId, productName, reason,
                refundMethod, refundAmount, ReturnStatus.PENDING_REVIEW);
    }

    /**
     * 创建售后单(可指定初始状态,2026-11-10 VIP 自动审核用)。
     *
     * <p>普通用户 → 待审核;黄金/钻石/黑金会员 → 直接「审核通过」(终态)。
     * 初始状态只允许这两个值(避免误把 REJECTED 写进新单);null 兜底为待审核。
     */
    public synchronized ReturnApplication createApplication(String orderNo,
                                                            String buyerId,
                                                            String itemId,
                                                            String productName,
                                                            String reason,
                                                            String refundMethod,
                                                            double refundAmount,
                                                            ReturnStatus initialStatus) {
        ReturnStatus status = (initialStatus == ReturnStatus.APPROVED)
                ? ReturnStatus.APPROVED : ReturnStatus.PENDING_REVIEW;
        ReturnApplication app = new ReturnApplication();
        app.setApplicationNo(nextNo());
        app.setOrderNo(orderNo);
        app.setBuyerId(buyerId);
        app.setItemId(itemId);
        app.setProductName(productName);
        app.setReason(reason);
        app.setRefundMethod(refundMethod);
        app.setRefundAmount(Math.round(refundAmount * 100.0) / 100.0);
        app.setStatus(status);
        app.setCreatedAt(Instant.now());
        ReturnApplication saved = repository.save(app);
        notifyIfApproved(saved);   // VIP 建单即终态 → 发布一次记忆事件
        return saved;
    }

    public ReturnApplication getApplication(String applicationNo) {
        return repository.findById(applicationNo).orElse(null);
    }

    /** 用户的售后单,按提交时间倒序(最新在前)。 */
    public List<ReturnApplication> listByUser(String userId) {
        return new ArrayList<>(repository.findByBuyerIdOrderByCreatedAtDesc(userId));
    }

    /** 全部售后单,按提交时间倒序(最新在前)——售后单管理列表用。 */
    public List<ReturnApplication> listAllReturns() {
        return new ArrayList<>(repository.findAllByOrderByCreatedAtDesc());
    }

    /** 该订单商品行是否已有占用态售后单(待审核/审核通过)。 */
    public ReturnApplication hasPending(String orderNo, String itemId) {
        List<ReturnApplication> found = repository
                .findByOrderNoAndItemIdAndStatusInOrderByCreatedAtDesc(
                        orderNo, itemId, ACTIVE_STATUSES);
        return found.isEmpty() ? null : found.get(0);
    }

    /**
     * 修改售后单状态(售后单管理"审核"用),返回更新后的售后单。
     *
     * @throws ReturnStore.ApplicationNotFoundException 单号不存在(调用方转 404)
     * @throws IllegalStateException                    终态防回退(调用方转 400)
     */
    public synchronized ReturnApplication updateReturnStatus(String applicationNo,
                                                             ReturnStatus status) {
        ReturnApplication app = repository.findById(applicationNo).orElse(null);
        if (app == null) {
            throw new ApplicationNotFoundException(applicationNo);
        }
        if (TERMINAL_STATUSES.contains(app.getStatus())) {
            throw new IllegalStateException(String.format(
                    "售后单 %s 已是终态「%s」,不允许再修改状态", applicationNo, app.getStatus().value));
        }
        app.setStatus(status);
        ReturnApplication saved = repository.save(app);
        notifyIfApproved(saved);   // 待审核 → 审核通过 → 发布一次记忆事件
        return saved;
    }

    /** 清空售后单(测试用);序号基线来自库,清空后重新从 RA20260001 开始。 */
    public synchronized void resetStore() {
        repository.deleteAll();
    }

    /** 仅「审核通过」终态发布事件;REJECTED / PENDING_REVIEW 一律不写记忆。 */
    private void notifyIfApproved(ReturnApplication app) {
        if (memoEvents == null || app == null || app.getStatus() != ReturnStatus.APPROVED) {
            return;
        }
        memoEvents.publishReturnEvent(app);
    }

    /** 售后单不存在(数据层) → 控制器转 404。 */
    public static class ApplicationNotFoundException extends RuntimeException {
        public ApplicationNotFoundException(String applicationNo) {
            super("售后单不存在: " + applicationNo);
        }
    }
}
