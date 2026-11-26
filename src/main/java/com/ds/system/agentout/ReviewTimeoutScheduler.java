package com.ds.system.agentout;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 高价退货人工审核超时扫描:30 分钟无人处理的待办自动走兜底。
 *
 * <p>异步人工审核链路的一环:待办 PENDING 超过 timeoutAt(ls 载荷
 * timeout_seconds,默认 30 分钟)→ 原子领取(PENDING → TIMEOUT,与管理员
 * 点击竞态时单赢家)→ 调 ls-quickstart /resume(decision.type="timeout"),
 * 由智能体合成"审核超时 + 转人工电话"话术回复顾客,最终回复落 result_text。
 *
 * <p>自愈:resume 调用失败(ls 服务未就绪等)→ 待办改回 PENDING,下一轮
 * 扫描重试;ls 侧状态丢失(服务重启)→ 按"状态失效"收尾并告知顾客重新发起。
 *
 * <p>扫描间隔走 AppSettings.review_timeout_scan_seconds(默认 60s,
 * .env 可配);调度开关在 AppConfig 的 @EnableScheduling。
 */
@Component
public class ReviewTimeoutScheduler {

    private static final Logger log = LoggerFactory.getLogger(ReviewTimeoutScheduler.class);

    private final ReviewResumeService reviewService;

    public ReviewTimeoutScheduler(ReviewResumeService reviewService) {
        this.reviewService = reviewService;
    }

    @Scheduled(fixedDelayString = "#{@appSettings.reviewTimeoutScanSeconds * 1000}")
    public void sweep() {
        try {
            int handled = reviewService.sweepTimeouts();
            if (handled > 0) {
                log.info("[人工审核] 超时扫描处理 {} 条待办(已走兜底)", handled);
            }
        } catch (Exception e) { // noqa: BLE001 —— 定时任务异常不外抛,下轮继续
            log.warn("[人工审核] 超时扫描异常(下轮继续): {}", e.toString());
        }
    }
}
