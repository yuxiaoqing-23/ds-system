package com.ds.system.data;

import com.ds.system.model.HumanTicket;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * 人工客服工单存储(2026-11-10 起由 JPA 仓储支撑,替代原内存 ConcurrentHashMap),
 * 对齐 Python 版 app.data.tickets。
 *
 * <p>与售后单同批补齐"可变业务状态全部持久化":escalate_to_human 生成的
 * 工单重启后不丢,工单号从库里恢复顺序号基线,不会与历史工单撞主键。
 * 公开 API 与内存版完全一致(HumanTool 零改动)。
 */
// 注意:用 @Component 而非 @Repository——本类是存储门面(带业务校验),
// @Repository 会被 Spring Data 的 PersistenceExceptionTranslationInterceptor 代理,
// 把业务异常(IllegalArgumentException/IllegalStateException)翻译成
// InvalidDataAccessApiUsageException,导致 GlobalExceptionHandler 的 400 规则失效→500。
@Component
public class TicketStore {

    private final TicketRepository repository;

    public TicketStore(TicketRepository repository) {
        this.repository = repository;
    }

    /**
     * 下一个工单号:库里最大单号 + 1(TK + 8 位数字,如 TK20260001 → TK20260002)。
     * 基线 20260000 保证空库第一单仍是 TK20260001;非数字单号跳过。
     * synchronized 与 createTicket 共用一把锁,避免并发拿到同一个号。
     */
    private synchronized String nextNo() {
        long max = 20260000L;
        for (String no : repository.findAllTicketNos()) {
            String digits = no.startsWith("TK") ? no.substring(2) : no;
            try {
                max = Math.max(max, Long.parseLong(digits));
            } catch (NumberFormatException ignored) {
                // 非数字单号跳过(演示数据不会出现)
            }
        }
        return "TK" + (max + 1);
    }

    /** 创建人工工单(状态默认"等待接入"),返回带单号的完整记录。 */
    public synchronized HumanTicket createTicket(String userId, String userName, String reason) {
        HumanTicket ticket = new HumanTicket();
        ticket.setTicketNo(nextNo());
        ticket.setUserId(userId);
        ticket.setUserName(userName);
        ticket.setReason((reason == null || reason.isBlank()) ? "用户请求转人工" : reason);
        ticket.setCreatedAt(Instant.now());
        return repository.save(ticket);
    }

    public HumanTicket getTicket(String ticketNo) {
        return repository.findById(ticketNo).orElse(null);
    }

    /** 用户的工单,按创建时间倒序(最新在前)。 */
    public List<HumanTicket> listByUser(String userId) {
        return new ArrayList<>(repository.findByUserIdOrderByCreatedAtDesc(userId));
    }

    /** 清空工单(测试用);序号基线来自库,清空后重新从 TK20260001 开始。 */
    public synchronized void resetStore() {
        repository.deleteAll();
    }
}
