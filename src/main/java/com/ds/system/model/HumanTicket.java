package com.ds.system.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * 人工客服工单(对齐 Python 版 HumanTicket,用户说"转人工"或情绪激动时落地)。
 *
 * <p>持久化(2026-11-10):由内存 Map 迁为 JPA 实体(H2 文件库 ./data/dsdb),
 * 与售后单一并补齐"可变业务状态全部持久化";重启后工单号从库里恢复,
 * 不会与历史工单撞号。模型类即实体,HumanTool 的调用方式不变。
 */
@Entity
@Table(name = "app_human_ticket")
public class HumanTicket {

    /** 工单号,如 TK20260001。 */
    @Id
    @Column(length = 32, nullable = false)
    private String ticketNo;
    @Column(length = 32)
    private String userId;
    @Column(length = 64)
    private String userName;
    /** 转人工原因(用户诉求摘要)。 */
    @Column(length = 1024)
    private String reason;
    @Enumerated(EnumType.STRING)
    @Column(length = 24)
    private TicketStatus status = TicketStatus.WAITING;
    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    public HumanTicket() {
    }

    public String getTicketNo() {
        return ticketNo;
    }

    public void setTicketNo(String ticketNo) {
        this.ticketNo = ticketNo;
    }

    public String getUserId() {
        return userId;
    }

    public void setUserId(String userId) {
        this.userId = userId;
    }

    public String getUserName() {
        return userName;
    }

    public void setUserName(String userName) {
        this.userName = userName;
    }

    public String getReason() {
        return reason;
    }

    public void setReason(String reason) {
        this.reason = reason;
    }

    public TicketStatus getStatus() {
        return status;
    }

    public void setStatus(TicketStatus status) {
        this.status = status;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }
}
