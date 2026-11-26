package com.ds.system.data;

import com.ds.system.model.Order;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

/**
 * 订单 JPA 仓储(2026-11-10 由内存 Map 迁入,与 UserRepository 共用 H2 文件库
 * ./data/dsdb,ddl-auto: update 自动建表)。
 *
 * <p>迁移动机:订单管理页在页面上编辑/新增的订单重启后不能丢(用户管理已持久化,
 * 订单是同一套数据可视化 + agent 交互验证链路,语义需一致)。
 *
 * <p>派生查询覆盖 OrderStore 全部门面需求:按下单时间倒序、按购买人过滤、
 * 删除用户前的孤儿订单阻断、新建订单号 max+1。排序在 DB 侧完成,
 * 但返回列表仍由门面再包一层 ArrayList(控制器会 removeIf 做筛选)。
 */
@Repository
public interface OrderRepository extends JpaRepository<Order, String> {

    /** 全部订单,按下单时间倒序(订单管理列表用)。 */
    List<Order> findAllByOrderByCreatedAtDesc();

    /** 某用户的订单,按下单时间倒序(最新在前)。 */
    List<Order> findByBuyerIdOrderByCreatedAtDesc(String buyerId);

    /** 用户是否有关联订单(删除用户前的阻断校验)。 */
    boolean existsByBuyerId(String buyerId);

    /** 全部订单号(新订单号 = 当前最大号 + 1)。 */
    @Query("select o.orderNo from Order o")
    List<String> findAllOrderNos();
}
