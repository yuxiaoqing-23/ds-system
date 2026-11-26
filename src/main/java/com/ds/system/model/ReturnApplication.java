package com.ds.system.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * 售后单(退货申请提交后的落地凭证),对齐 Python 版 ReturnApplication。
 *
 * <p>check_return_rules 负责"能不能退",submit_return_application 负责
 * "提交并生成售后单号"。
 *
 * <p>持久化(2026-11-10):由内存 Map 迁为 JPA 实体(H2 文件库 ./data/dsdb,
 * 与 User / Order / AuditLog / ReviewNotification 同库,ddl-auto: update 自动建表)。
 * 页面「售后单管理」审核出的状态、agent 退货提交生成的单号,重启后不再丢失。
 *
 * <p>@Id 落在字段上 → Hibernate 用字段访问;模型类即实体,不额外拆 DTO,
 * 保持 ReturnStore / ReturnTools / OrderController 的公开接口零改动。
 * status 按枚举名存库(EnumType.STRING),避免枚举顺序变化导致语义漂移。
 */
@Entity
@Table(name = "app_return_application")
public class ReturnApplication {

    /** 售后单号,如 RA20260001。 */
    @Id
    @Column(length = 32, nullable = false)
    private String applicationNo;
    /** 原订单号。 */
    @Column(length = 32, nullable = false)
    private String orderNo;
    /** 购买人 ID(与当前用户比对归属)。 */
    @Column(length = 32, nullable = false)
    private String buyerId;
    /** 退货商品行 ID。 */
    @Column(length = 64)
    private String itemId;
    /** 商品名称(提交时快照,便于售后列表展示)。 */
    @Column(length = 256)
    private String productName;
    /** 退货原因(ReturnReason 值)。 */
    @Column(length = 128)
    private String reason;
    /** 退款方式(RefundMethod 值)。 */
    @Column(length = 64)
    private String refundMethod;
    /** 退款金额(元,= 商品行小计)。 */
    private double refundAmount;
    /** 售后单状态。 */
    @Enumerated(EnumType.STRING)
    @Column(length = 24, nullable = false)
    private ReturnStatus status = ReturnStatus.PENDING_REVIEW;
    /** 提交时间。 */
    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    public ReturnApplication() {
    }

    public String getApplicationNo() {
        return applicationNo;
    }

    public void setApplicationNo(String applicationNo) {
        this.applicationNo = applicationNo;
    }

    public String getOrderNo() {
        return orderNo;
    }

    public void setOrderNo(String orderNo) {
        this.orderNo = orderNo;
    }

    public String getBuyerId() {
        return buyerId;
    }

    public void setBuyerId(String buyerId) {
        this.buyerId = buyerId;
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

    public String getReason() {
        return reason;
    }

    public void setReason(String reason) {
        this.reason = reason;
    }

    public String getRefundMethod() {
        return refundMethod;
    }

    public void setRefundMethod(String refundMethod) {
        this.refundMethod = refundMethod;
    }

    public double getRefundAmount() {
        return refundAmount;
    }

    public void setRefundAmount(double refundAmount) {
        this.refundAmount = refundAmount;
    }

    public ReturnStatus getStatus() {
        return status;
    }

    public void setStatus(ReturnStatus status) {
        this.status = status;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }
}
