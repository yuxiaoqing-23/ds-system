package com.ds.system.agentout;

import com.ds.system.config.AppSettings;
import com.ds.system.data.ReviewNotificationStore;
import com.ds.system.data.UserStore;
import com.ds.system.auth.JwtService;
import com.ds.system.model.ReviewNotification;
import com.ds.system.model.ReviewStatus;
import com.ds.system.model.User;
import com.ds.system.model.UserContext;
import com.ds.system.model.UserRole;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;

/**
 * 高价退货人工审核的恢复编排(控制器与定时扫描共用)。
 *
 * <p>异步人工审核链路(2026-10-21 起):
 * <ol>
 *   <li>ls-quickstart 图内 interrupt → SSE 事件带回载荷 →
 *       {@link #registerInterrupt} 落待办(PENDING,按订单幂等);</li>
 *   <li>管理员点通过/拒绝 → {@link #decide} 原子决策后调 ls /resume,
 *       最终回复落 result_text(顾客端轮询渲染);</li>
 *   <li>30 分钟无人处理 → {@link #sweepTimeouts} 原子领取后调
 *       /resume(timeout)兜底。</li>
 * </ol>
 *
 * <p>关键不变量:
 * <ul>
 *   <li>决策/超时领取都是原子转换(PENDING 才可动),管理员点击与定时扫描
 *       竞态时单赢家,不会"刚点完通过又被判超时";</li>
 *   <li>resume 需要**申请人**的 JWT(MCP 工具回调做归属校验)——管理员浏览器
 *       里没有顾客令牌,这里按用户表现签一枚(JWT 解析以用户表为权威,安全);</li>
 *   <li>resume 调用失败 → 待办改回 PENDING 自愈重试,不卡死;</li>
 *   <li>恢复后模型再次提交高价退货(status=interrupted)→ 再落一条待办
 *       (同订单幂等只在 PENDING 上做,旧待办已终态,允许第二轮)。</li>
 * </ul>
 */
@Component
public class ReviewResumeService {

    private static final Logger log = LoggerFactory.getLogger(ReviewResumeService.class);

    private final ReviewNotificationStore store;
    private final LsQuickstartClient agentClient;
    private final UserStore userStore;
    private final JwtService jwtService;
    private final AppSettings settings;

    public ReviewResumeService(ReviewNotificationStore store, LsQuickstartClient agentClient,
                               UserStore userStore, JwtService jwtService, AppSettings settings) {
        this.store = store;
        this.agentClient = agentClient;
        this.userStore = userStore;
        this.jwtService = jwtService;
        this.settings = settings;
    }

    // ---------- 1. interrupt 落待办 ----------

    /**
     * 把 ls-quickstart 的 interrupt 载荷落成待办(幂等:同订单已有 PENDING
     * 则返回现有那条——模型重复提交 / 审核期顾客又发消息都会再收到 interrupt)。
     */
    public ReviewNotification registerInterrupt(JsonNode payload, String sessionId) {
        JsonNode amount = payload.path("refund_amount");
        JsonNode threshold = payload.path("threshold");
        return store.create(
                payload.path("order_id").asText(""),
                payload.path("item_id").asText(""),
                payload.path("product_name").asText(""),
                amount.isNumber() ? amount.asDouble() : null,
                threshold.isNumber() ? threshold.asDouble() : null,
                payload.path("return_reason").asText(""),
                payload.path("refund_method").asText(""),
                payload.path("applicant").asText(""),
                payload.path("applicant_name").asText(""),
                sessionId,
                payload.path("interrupt_id").asText(""),
                payload.path("description").asText(""),
                (long) payload.path("timeout_seconds").asDouble(1800));
    }

    // ---------- 2. 管理员决策 → /resume ----------

    /**
     * 管理员审核(通过/拒绝)并恢复智能体执行。
     *
     * @throws ReviewNotificationStore.ReviewStateException 待办不存在/已被处理(转 400)
     * @throws LsQuickstartClient.AgentServiceException      resume 调用失败(已改回 PENDING,转 5xx)
     */
    public ReviewNotification decide(String id, boolean approve, String remark,
                                     UserContext admin) {
        ReviewNotification n = store.decide(id, approve, remark, admin.getUserId());
        log.info("[人工审核] 管理员决策 | id={} | order_id={} | 决策={} | 管理员={}",
                id, n.getOrderId(), approve ? "通过" : "拒绝", admin.getUserId());
        JsonNode result = resumeOrRevert(n, approve ? "approve" : "reject", remark);
        applyResult(n, result);
        if ("interrupted".equals(result.path("status").asText(""))) {
            // 恢复后模型再次提交高价退货:再落一条待办(第二轮)
            JsonNode interrupt = result.path("interrupt");
            if (interrupt.isObject()) {
                ReviewNotification again = registerInterrupt(interrupt, n.getSessionId());
                log.warn("[人工审核] 恢复后再次触发高价审核 | 新待办 id={} | order_id={}",
                        again.getId(), again.getOrderId());
            }
        }
        return n;
    }

    // ---------- 3. 定时扫描超时 → /resume(timeout) ----------

    /**
     * 扫描超时未处理的待办并走兜底(原子领取,单赢家)。
     *
     * @return 本轮实际处理的待办数
     */
    public int sweepTimeouts() {
        List<ReviewNotification> expired = store.findExpiredPending();
        int handled = 0;
        for (ReviewNotification n : expired) {
            if (!store.claimTimeout(n.getId())) {
                continue; // 管理员抢先处理(竞态落败)
            }
            log.warn("[人工审核] 超时无人处理,走兜底 | id={} | order_id={} | 申请人={}",
                    n.getId(), n.getOrderId(), n.getApplicantId());
            try {
                JsonNode result = resumeOrRevert(n, "timeout", "");
                applyResult(n, result);
                handled += 1;
            } catch (LsQuickstartClient.AgentServiceException e) {
                // resumeOrRevert 已改回 PENDING,下轮扫描重试;不计入处理数
                log.warn("[人工审核] 超时兜底 resume 失败(下轮重试) | id={} | 错误={}",
                        n.getId(), e.getMessage());
            }
        }
        return handled;
    }

    // ---------- 内部 ----------

    /** 调 /resume;失败则把待办改回 PENDING(自愈)并上抛。 */
    private JsonNode resumeOrRevert(ReviewNotification n, String decisionType, String remark) {
        User applicant = userStore.getUserById(n.getApplicantId());
        if (applicant == null) {
            // 申请人被删:没有 JWT 可签,无法恢复——按"状态失效"收尾(不再重试)
            log.warn("[人工审核] 申请人不存在,无法恢复 | id={} | applicant={}",
                    n.getId(), n.getApplicantId());
            return JsonNodeFactory.instance.objectNode().put("status", "no_pending");
        }
        // 为申请人现签一枚 JWT(管理员浏览器里没有顾客令牌;JWT 解析以用户表为权威)
        String token = jwtService.createAccessToken(
                applicant.getUserId(), applicant.getUsername(), applicant.getRole(),
                settings.getJwtExpireMinutes());
        UserContext applicantCtx = new UserContext(
                applicant.getUserId(), applicant.getUsername(),
                applicant.getEmail(), applicant.getPhone(), applicant.getRole());
        try {
            return agentClient.resume(applicantCtx, n.getSessionId(), decisionType, remark, token,
                    MDC.get("traceId"));
        } catch (LsQuickstartClient.AgentServiceException e) {
            store.revertToPending(n.getId());
            throw e;
        }
    }

    /** /resume 结果落库:最终回复 → result_text;状态失效 → 说明文案。 */
    private void applyResult(ReviewNotification n, JsonNode result) {
        String status = result.path("status").asText("");
        if ("no_pending".equals(status)) {
            // 图里没有挂起审核(ls 服务重启丢状态 / 申请人被删):申请未提交,如实告知
            store.markResult(n.getId(),
                    "审核未能继续(待办状态已失效),本次退货申请未提交,请重新发起。");
            return;
        }
        store.markResult(n.getId(), result.path("reply").asText(""));
    }

    /** 供管理页/顾客端读取(包一层,避免控制器直接摸 store)。 */
    public List<ReviewNotification> listAll() {
        return store.listAll();
    }

    public List<ReviewNotification> listByApplicant(String userId) {
        return store.listByApplicant(userId);
    }

    public ReviewNotification get(String id) {
        return store.get(id);
    }

    /** 待办是否已超时(懒过期判断,前端可据此置灰)。 */
    public boolean isExpired(ReviewNotification n) {
        return n.getStatus() == ReviewStatus.PENDING
                && n.getTimeoutAt() != null
                && n.getTimeoutAt().isBefore(Instant.now());
    }
}
