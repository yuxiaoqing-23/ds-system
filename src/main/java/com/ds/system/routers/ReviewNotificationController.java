package com.ds.system.routers;

import com.ds.system.agentout.LsQuickstartClient.AgentServiceException;
import com.ds.system.agentout.ReviewResumeService;
import com.ds.system.auth.CurrentUser;
import com.ds.system.auth.RequireAdmin;
import com.ds.system.data.ReviewNotificationStore.ReviewStateException;
import com.ds.system.model.ReviewNotification;
import com.ds.system.model.UserContext;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * 高价退货人工审核待办路由(异步人工审核方案,2026-10-21 起)。
 *
 * <p>链路:顾客退货(金额 &gt; 1 万)→ ls-quickstart 图内 interrupt → SSE 事件
 * 带回载荷 → {@link com.ds.system.routers.AgentController} 落待办(PENDING),
 * 本次对话请求结束;管理员在本页面处理:
 * <ul>
 *   <li>GET  /api/review-notifications          待办列表(仅管理员);</li>
 *   <li>GET  /api/review-notifications/mine     我的审核(顾客,轮询审核状态);</li>
 *   <li>PUT  /api/review-notifications/{id}/decision
 *        通过/拒绝(仅管理员)→ 调 ls-quickstart /resume 恢复执行,
 *        最终回复落 result_text。</li>
 * </ul>
 *
 * <p>30 分钟无人处理由定时扫描({@link com.ds.system.agentout.ReviewTimeoutScheduler})
 * 自动走超时兜底,无需人工干预。
 *
 * <p>错误一律 {"detail": ...}:待办不存在/已被处理 → 400;resume 下游失败 → 5xx
 * (待办已改回 PENDING,可重试)。
 */
@RestController
@RequestMapping("/api/review-notifications")
public class ReviewNotificationController {

    private static final Logger log = LoggerFactory.getLogger(ReviewNotificationController.class);

    private final ReviewResumeService reviewService;

    public ReviewNotificationController(ReviewResumeService reviewService) {
        this.reviewService = reviewService;
    }

    // ---------- 出/入参模型 ----------

    /** 待办列表页(与用户管理同风格)。 */
    public static class ReviewPage {
        public final int total;
        public final List<ReviewNotification> items;

        public ReviewPage(List<ReviewNotification> list) {
            this.items = new ArrayList<>(list);
            this.total = items.size();
        }
    }

    /** 决策入参:decision=approve(通过)/ reject(拒绝);remark=审核意见(可选)。 */
    public static class DecisionRequest {
        @NotBlank(message = "决策不能为空(approve / reject)")
        private String decision;
        private String remark;

        public DecisionRequest() {
        }

        public String getDecision() {
            return decision;
        }

        public void setDecision(String decision) {
            this.decision = decision;
        }

        public String getRemark() {
            return remark;
        }

        public void setRemark(String remark) {
            this.remark = remark;
        }
    }

    // ---------- 接口 ----------

    /** 待办列表(仅管理员,最新在前)。 */
    @RequireAdmin
    @GetMapping
    public ReviewPage list() {
        return new ReviewPage(reviewService.listAll());
    }

    /** 我的审核(当前登录顾客,轮询审核状态/结果)。 */
    @GetMapping("/mine")
    public ReviewPage mine(@CurrentUser UserContext user) {
        return new ReviewPage(reviewService.listByApplicant(user.getUserId()));
    }

    /**
     * 管理员审核:通过/拒绝 → 调 ls-quickstart /resume 恢复执行。
     *
     * <p>响应体是更新后的待办(result_text 为恢复后的最终 AI 回复,
     * 顾客端"我的审核"轮询到它即可渲染)。
     */
    @RequireAdmin
    @PutMapping("/{id}/decision")
    public ReviewNotification decide(@PathVariable String id,
                                     @Valid @RequestBody DecisionRequest req,
                                     @CurrentUser UserContext admin) {
        boolean approve;
        if ("approve".equalsIgnoreCase(req.getDecision())) {
            approve = true;
        } else if ("reject".equalsIgnoreCase(req.getDecision())) {
            approve = false;
        } else {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "decision 仅支持 approve(通过) / reject(拒绝)");
        }
        try {
            return reviewService.decide(id, approve, req.getRemark(), admin);
        } catch (ReviewStateException e) {
            // 待办不存在 / 已被处理(并发点击或已被定时扫描判超时)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        } catch (AgentServiceException e) {
            // resume 下游失败:待办已改回 PENDING,可重试
            log.warn("[人工审核] 决策恢复失败(待办已回退 PENDING,可重试) | id={} | 错误={}",
                    id, e.getMessage());
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                    "审核结果同步到智能体失败,请稍后重试:" + e.getMessage());
        }
    }
}
