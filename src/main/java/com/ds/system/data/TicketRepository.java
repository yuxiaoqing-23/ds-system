package com.ds.system.data;

import com.ds.system.model.HumanTicket;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

/**
 * 人工客服工单 JPA 仓储(2026-11-10 由内存 Map 迁入,H2 文件库 ./data/dsdb)。
 *
 * <p>与 ReturnRepository 同一套路:列表按创建时间倒序,findAllTicketNos 供
 * 工单号在重启后从库里恢复顺序号基线(避免与历史工单撞号)。
 */
@Repository
public interface TicketRepository extends JpaRepository<HumanTicket, String> {

    /** 某用户的工单,按创建时间倒序(最新在前)。 */
    List<HumanTicket> findByUserIdOrderByCreatedAtDesc(String userId);

    /** 全部工单号(新工单号 = 当前最大号 + 1)。 */
    @Query("select t.ticketNo from HumanTicket t")
    List<String> findAllTicketNos();
}
