package com.ds.system.memo;

import com.ds.system.agentout.LsQuickstartClient;
import com.ds.system.model.ReturnApplication;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 售后单终态事件 → ls-quickstart 长期记忆的**异步**回调发布器。
 *
 * <p>为什么异步 fire-and-forget:
 * <ul>
 *   <li>记忆只是增强能力,ls-quickstart 未启动 / 超时 / 返回 5xx 都绝不能
 *       让管理员审核失败或让顾客提交退货卡住(与模型审计同原则);</li>
 *   <li>{@code ReturnStore.createApplication / updateReturnStatus} 是
 *       synchronized 方法,同步 HTTP 会长时间持锁。</li>
 * </ul>
 *
 * <p>只发布「审核通过」终态(含 VIP 建单即审核通过);按 application_no
 * 的幂等由 Python 侧 profile 的 ``_counted`` 保证,重复回调不会重复计数。
 */
@Component
public class MemoEventPublisher {

    private static final Logger log = LoggerFactory.getLogger(MemoEventPublisher.class);

    private static final Executor EXECUTOR = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "memo-event");
        t.setDaemon(true);
        return t;
    });

    private final LsQuickstartClient client;

    public MemoEventPublisher(LsQuickstartClient client) {
        this.client = client;
    }

    /** 发布一次退货终态事件(调用方已确认 status=APPROVED)。 */
    public void publishReturnEvent(ReturnApplication app) {
        if (app == null) {
            return;
        }
        CompletableFuture.runAsync(() -> {
            try {
                client.recordReturnEvent(
                        app.getBuyerId(), app.getApplicationNo(),
                        app.getReason(), app.getStatus().value);
                log.info("[长期记忆] 退货终态事件已回传 | user={} | 单号={} | 原因={}",
                        app.getBuyerId(), app.getApplicationNo(), app.getReason());
            } catch (Exception e) {  // 回调失败不影响售后单主流程
                log.warn("[长期记忆] 退货终态事件回传失败(忽略) | 单号={} | 错误={}",
                        app.getApplicationNo(), e.toString());
            }
        }, EXECUTOR);
    }
}
