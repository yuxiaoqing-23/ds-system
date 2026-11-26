package com.ds.system.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * 高价退货人工审核待办(ls-quickstart interrupt 载荷的 ds-system 侧落地)。
 *
 * <p>异步人工审核链路:顾客退货请求(金额 &gt; 1 万)→ ls-quickstart 图内
 * interrupt,SSE 事件把载荷带回本项目 → 落本待办(PENDING),本次对话请求结束;
 * 管理员在管理页点通过/拒绝 → 调 ls-quickstart /resume 恢复执行,最终回复
 * 落 {@link #resultText},顾客端轮询"我的审核"渲染结果;30 分钟无人处理 →
 * 定时扫描调 /resume(timeout)兜底。
 *
 * <p>字段与 ls-quickstart review_gate.build_review_payload 的 snake_case
 * 契约一一对应(Jackson snake_case 输出,前端零转换)。
 *
 * <p>持久化(2026-11-05 supervisor 改造):由内存 Map 迁为 JPA 实体
 * (沿用 AuditLog 先例:模型类即实体),支撑"两个服务重启后审核待办不丢、
 * 流程可从断点继续"。状态迁移的原子性(单赢家)由
 * {@code ReviewNotificationRepository} 的 @Modifying 更新保证。
 */
@Entity
@Table(name = "review_notification", indexes = {
        @Index(name = "idx_rn_order_status", columnList = "orderId,status"),
        @Index(name = "idx_rn_applicant", columnList = "applicantId"),
        @Index(name = "idx_rn_status_timeout", columnList = "status,timeoutAt")
})
public class ReviewNotification {

    /** 待办单号(RN2026xxxx)。 */
    @Id
    @Column(length = 32)
    private String id;
    /** 退货订单号(幂等键:同一订单同时只允许一条 PENDING)。 */
    private String orderId;
    /** 商品行 item_id(形如 订单号-1)。 */
    private String itemId;
    private String productName;
    /** 退款金额(元);ls 侧回溯对话历史得到,理论非空,防御性留 null。 */
    private Double refundAmount;
    /** 触发审核的金额阈值(元)。 */
    private Double threshold;
    private String returnReason;
    private String refundMethod;
    /** 申请人(顾客)user_id / 用户名。 */
    private String applicantId;
    private String applicantName;
    /** 会话标识(/resume 定位挂起线程用:thread_id = applicantId:sessionId)。 */
    private String sessionId;
    /** ls-quickstart 的 Interrupt.id(留痕/排查用,恢复不依赖它)。 */
    private String interruptId;
    /** 管理员通知摘要(官方 ToolApprovalRequest.description)。 */
    @Lob
    private String description;

    @Enumerated(EnumType.STRING)
    @Column(length = 16, nullable = false)
    private ReviewStatus status = ReviewStatus.PENDING;
    /** 审核意见(管理员填写,拒绝时展示给顾客)。 */
    private String decisionRemark;
    /** 处理管理员 user_id(超时为空)。 */
    private String decidedBy;
    private Instant decidedAt;
    /** /resume 跑完后的最终 AI 回复(顾客端渲染)。 */
    @Lob
    private String resultText;

    private Instant createdAt;
    /** 超时时刻 = createdAt + ls 载荷 timeout_seconds(默认 30 分钟)。 */
    private Instant timeoutAt;

    public ReviewNotification() {
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getOrderId() {
        return orderId;
    }

    public void setOrderId(String orderId) {
        this.orderId = orderId;
    }

    public String getItemId() {
        return itemId;
    }

    public void setItemId(String itemId) {
        this.itemId = itemId;
    }

    public String getProductName() {
        return productName;
    }

    public void setProductName(String productName) {
        this.productName = productName;
    }

    public Double getRefundAmount() {
        return refundAmount;
    }

    public void setRefundAmount(Double refundAmount) {
        this.refundAmount = refundAmount;
    }

    public Double getThreshold() {
        return threshold;
    }

    public void setThreshold(Double threshold) {
        this.threshold = threshold;
    }

    public String getReturnReason() {
        return returnReason;
    }

    public void setReturnReason(String returnReason) {
        this.returnReason = returnReason;
    }

    public String getRefundMethod() {
        return refundMethod;
    }

    public void setRefundMethod(String refundMethod) {
        this.refundMethod = refundMethod;
    }

    public String getApplicantId() {
        return applicantId;
    }

    public void setApplicantId(String applicantId) {
        this.applicantId = applicantId;
    }

    public String getApplicantName() {
        return applicantName;
    }

    public void setApplicantName(String applicantName) {
        this.applicantName = applicantName;
    }

    public String getSessionId() {
        return sessionId;
    }

    public void setSessionId(String sessionId) {
        this.sessionId = sessionId;
    }

    public String getInterruptId() {
        return interruptId;
    }

    public void setInterruptId(String interruptId) {
        this.interruptId = interruptId;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public ReviewStatus getStatus() {
        return status;
    }

    public void setStatus(ReviewStatus status) {
        this.status = status;
    }

    public String getDecisionRemark() {
        return decisionRemark;
    }

    public void setDecisionRemark(String decisionRemark) {
        this.decisionRemark = decisionRemark;
    }

    public String getDecidedBy() {
        return decidedBy;
    }

    public void setDecidedBy(String decidedBy) {
        this.decidedBy = decidedBy;
    }

    public Instant getDecidedAt() {
        return decidedAt;
    }

    public void setDecidedAt(Instant decidedAt) {
        this.decidedAt = decidedAt;
    }

    public String getResultText() {
        return resultText;
    }

    public void setResultText(String resultText) {
        this.resultText = resultText;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }

    public Instant getTimeoutAt() {
        return timeoutAt;
    }

    public void setTimeoutAt(Instant timeoutAt) {
        this.timeoutAt = timeoutAt;
    }
}
