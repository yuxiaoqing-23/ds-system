package com.ds.system.data;

import com.ds.system.model.ReturnApplication;
import com.ds.system.model.ReturnStatus;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

/**
 * 售后单 JPA 仓储(2026-11-10 由内存 Map 迁入,与 User / Order / AuditLog /
 * ReviewNotification 共用 H2 文件库 ./data/dsdb,ddl-auto: update 自动建表)。
 *
 * <p>派生查询覆盖 ReturnStore 全部门面需求:列表按提交时间倒序、按购买人过滤、
 * "同一订单商品行是否已有进行中的售后单"去重键、单号顺序号恢复。
 * 排序/过滤在 SQL 侧完成,门面仍包一层 ArrayList(控制器会 removeIf 做筛选)。
 */
@Repository
public interface ReturnRepository extends JpaRepository<ReturnApplication, String> {

    /** 全部售后单,按提交时间倒序(售后单管理列表用)。 */
    List<ReturnApplication> findAllByOrderByCreatedAtDesc();

    /** 某用户的售后单,按提交时间倒序。 */
    List<ReturnApplication> findByBuyerIdOrderByCreatedAtDesc(String buyerId);

    /**
     * 该订单商品行的"进行中"售后单(待审核 / 审核通过),按提交时间倒序。
     * hasPending 防重复提交用;statuses 由门面传入,状态机语义不写死在仓储里。
     */
    List<ReturnApplication> findByOrderNoAndItemIdAndStatusInOrderByCreatedAtDesc(
            String orderNo, String itemId, Collection<ReturnStatus> statuses);

    /** 全部售后单号(新单号 = 当前最大号 + 1,重启后恢复序号基线)。 */
    @Query("select a.applicationNo from ReturnApplication a")
    List<String> findAllApplicationNos();
}
