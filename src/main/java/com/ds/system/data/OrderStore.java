package com.ds.system.data;

import com.ds.system.model.Order;
import com.ds.system.model.OrderStatus;
import jakarta.annotation.PostConstruct;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * 订单数据存储(2026-11-10 起由 JPA 仓储支撑,替代原内存 ConcurrentHashMap)。
 *
 * <p>持久化动机:订单管理页在页面上「新增 / 编辑」的订单,服务重启后不能丢
 * (用户管理已迁 JPA,订单是同一套数据可视化 + agent 交互验证链路)。
 * 库为 H2 文件库 ./data/dsdb,与 User / AuditLog 同库,ddl-auto: update 自动建表。
 *
 * <p>demo 数据(库为空时播种一次):alice(1000)8 单、bob(2000)4 单,
 * 覆盖 7 种订单状态(「退货中」由退货流程产生);每人各有一笔「运输中」
 * 订单用于验证 query_logistics 的"最新一笔"语义。
 * ORD20240100(¥12,999)为高价黄金用例:退货提交会触发人工审核(HITL)。
 *
 * <p>约定:created_at 为 UTC;<b>新建订单的 created_at = 创建时刻</b>
 * (Instant.now()),因此新订单自然排在列表最前;listOrdersByUser /
 * listAllOrders 按下单时间倒序返回。
 *
 * <p>公开 API 与内存版完全一致(OrderController / OrderTools / ReturnTools /
 * UserController 零改动),仅内部换成 repository;新增 create / nextOrderNo
 * 供订单管理「新增订单」使用。
 */
// 注意:用 @Component 而非 @Repository——本类是存储门面(带业务校验),
// @Repository 会被 Spring Data 的 PersistenceExceptionTranslationInterceptor 代理,
// 把业务异常(IllegalArgumentException/IllegalStateException)翻译成
// InvalidDataAccessApiUsageException,导致 GlobalExceptionHandler 的 400 规则失效→500。
@Component
public class OrderStore {

    private final OrderRepository repository;

    public OrderStore(OrderRepository repository) {
        this.repository = repository;
    }

    /** demo 数据的确定性下单时间(UTC)。 */
    private static Instant dt(int y, int mo, int d, int h, int mi) {
        return java.time.LocalDateTime.of(y, mo, d, h, mi).atZone(ZoneOffset.UTC).toInstant();
    }

    @PostConstruct
    public void seed() {
        if (repository.count() > 0) {
            return;
        }
        List<Order> demo = List.of(
                // ---- alice ----
                new Order("ORD20240001", "1000", "Alice", "Alice",
                        "顺丰快递 SF1234567890,包裹已到达北京朝阳集散点",
                        OrderStatus.IN_TRANSIT, dt(2026, 10, 5, 10, 0),
                        "SKU-10086", "索尼 WH-1000XM5 无线降噪耳机", 1, 2099.00),
                new Order("ORD20240002", "1000", "Alice", "Alice",
                        "中通快递 ZT9876543210,驿站代收,取件码 A-2071",
                        OrderStatus.DELIVERED, dt(2026, 9, 28, 9, 30),
                        "SKU-10023", "Apple iPhone 15 Pro 硅胶手机壳", 1, 89.00),
                new Order("ORD20240004", "1000", "Alice", "Alice",
                        "待支付完成后安排发货",
                        OrderStatus.PENDING_PAYMENT, dt(2026, 10, 12, 20, 15),
                        "SKU-10241", "小米 Redmi Book 14 笔记本电脑", 1, 3899.00),
                new Order("ORD20240005", "1000", "Alice", "Alice",
                        "仓库备货中,预计 24 小时内出库",
                        OrderStatus.PENDING_SHIPMENT, dt(2026, 10, 11, 8, 40),
                        "SKU-10317", "罗技 MX Master 3S 无线鼠标", 1, 649.00),
                new Order("ORD20240006", "1000", "Alice", "Alice",
                        "圆通快递 YT5566778,已揽收,离开杭州转运中心",
                        OrderStatus.SHIPPED, dt(2026, 10, 10, 16, 20),
                        "SKU-10008", "Anker 65W 氮化镓充电器", 3, 129.00),
                // alice 最新一笔运输中(query_logistics 应返回这一笔)
                new Order("ORD20240009", "1000", "Alice", "Alice",
                        "京东物流 JD8899001,正在从上海分拨中心发往北京",
                        OrderStatus.IN_TRANSIT, dt(2026, 10, 13, 9, 0),
                        "SKU-30001", "三只松鼠 每日坚果大礼包", 1, 139.00),
                new Order("ORD20240099", "1000", "Alice", "Alice",
                        "京东物流 JD8899001,正在从上海分拨中心发往北京",
                        OrderStatus.IN_TRANSIT, dt(2026, 10, 13, 9, 0),
                        "SKU-30002", "膳魔师 不锈钢真空保温杯", 1, 99.00),
                // 高价订单:退款金额超 1 万元 → 退货提交需人工审核(HITL 黄金用例)。
                // created_at 早于 10/13 的两笔运输中单,避免抢占 query_logistics 的"最新一笔"语义
                new Order("ORD20240100", "1000", "Alice", "Alice",
                        "顺丰速运 SF7766554,已到达北京海淀营业点",
                        OrderStatus.IN_TRANSIT, dt(2026, 10, 12, 10, 0),
                        "SKU-30010", "Apple MacBook Air 13 M4 笔记本电脑", 1, 12999.00),
                // ---- bob ----
                new Order("ORD20240003", "2000", "Bob", "Bob",
                        "京东快递 JD555666777,快递员张师傅 138****0000 正在派送",
                        OrderStatus.OUT_FOR_DELIVERY, dt(2026, 10, 8, 14, 0),
                        "SKU-20091", "华为 WATCH GT4 智能手表", 1, 1488.00),
                new Order("ORD20240007", "2000", "Bob", "Bob",
                        "韵达快递 YD7788990,已放入小区快递柜,请 24 小时内取出",
                        OrderStatus.AWAITING_RECEIPT, dt(2026, 10, 9, 11, 5),
                        "SKU-20055", "飞利浦 HX6807 电动牙刷", 1, 399.00),
                new Order("ORD20240008", "2000", "Bob", "Bob",
                        "申通快递 ST3344556,已从上海分拨中心发出",
                        OrderStatus.SHIPPED, dt(2026, 10, 7, 13, 45),
                        "SKU-20112", "耐克 Air Zoom Pegasus 40 跑步鞋", 1, 899.00),
                // bob 最新一笔运输中(query_logistics 应返回这一笔)
                new Order("ORD20240010", "2000", "Bob", "Bob",
                        "顺丰快递 SF7788990,已到达广州天河集散点",
                        OrderStatus.IN_TRANSIT, dt(2026, 10, 13, 15, 30),
                        "SKU-10086", "索尼 WH-1000XM5 无线降噪耳机", 1, 2099.00));
        repository.saveAll(demo);
    }

    public Order getOrderByNo(String orderNo) {
        seed();
        return repository.findById(orderNo).orElse(null);
    }

    /** 用户的订单,按下单时间倒序(最新在前)。 */
    public List<Order> listOrdersByUser(String userId) {
        seed();
        return new ArrayList<>(repository.findByBuyerIdOrderByCreatedAtDesc(userId));
    }

    /** 用户最新一笔指定状态的订单(query_logistics 用:运输中)。 */
    public Order getLatestOrderByStatus(String userId, OrderStatus status) {
        for (Order o : listOrdersByUser(userId)) {
            if (o.getStatus() == status) {
                return o;
            }
        }
        return null;
    }

    /** 用户是否有关联订单(删除用户前的阻断校验:有订单 → 400,防造出孤儿订单)。 */
    public boolean hasOrders(String userId) {
        seed();
        return repository.existsByBuyerId(userId);
    }

    /**
     * 按商品名模糊匹配当前用户的订单(用户只记得商品名、不记得订单号时用):
     * 关键词是商品名的子串,或商品名是关键词的子串。
     */
    public List<Order> findOrdersByProductName(String userId, String keyword) {
        String kw = keyword == null ? "" : keyword.trim();
        if (kw.isEmpty()) {
            return List.of();
        }
        List<Order> hits = new ArrayList<>();
        for (Order o : listOrdersByUser(userId)) {
            String name = o.getProductName() == null ? "" : o.getProductName();
            if (name.contains(kw) || kw.contains(name)) {
                hits.add(o);
            }
        }
        return hits;
    }

    public List<Order> allOrders() {
        seed();
        return new ArrayList<>(repository.findAllByOrderByCreatedAtDesc());
    }

    /** 全部订单,按下单时间倒序(最新在前)——订单管理列表用。 */
    public List<Order> listAllOrders() {
        List<Order> list = allOrders();
        list.sort(Comparator.comparing(Order::getCreatedAt).reversed());
        return list;
    }

    /**
     * 下一个订单号 = 当前最大订单号 + 1。
     *
     * <p>只认形如 {@code ORD} + 纯数字的单号(演示数据都是这种),取数值最大
     * 再加 1,格式 {@code ORD%08d}(如最大 ORD20240100 → 新单 ORD20240101)。
     * 非数字单号跳过,不会让脏数据把生成器卡死。synchronized 与 create 共用
     * 同一把锁,避免并发建单拿到同一个号。
     */
    public synchronized String nextOrderNo() {
        seed();
        long max = 0;
        for (String no : repository.findAllOrderNos()) {
            String digits = no.startsWith("ORD") ? no.substring(3) : no;
            try {
                max = Math.max(max, Long.parseLong(digits));
            } catch (NumberFormatException ignored) {
                // 非数字单号跳过(演示数据不会出现)
            }
        }
        return String.format("ORD%08d", max + 1);
    }

    /**
     * 新建订单(订单管理页)。order_no 由后台生成,created_at 取创建时刻。
     *
     * <p>商品名称/单价/物流文案由调用方(OrderController)按 DemoCatalog 的
     * product_id / logistics_id 反查后传入,本方法只负责校验与落库。
     * 返回带单号的持久化订单。
     */
    public synchronized Order create(String buyerId, String buyerName, String recipient,
                                     String logisticsInfo, OrderStatus status,
                                     String productId, String productName,
                                     int quantity, double unitPrice) {
        seed();
        if (buyerId == null || buyerId.isBlank()) {
            throw new IllegalArgumentException("购买人ID不能为空");
        }
        if (productName == null || productName.isBlank()) {
            throw new IllegalArgumentException("商品名称不能为空");
        }
        if (quantity < 1) {
            throw new IllegalArgumentException("商品数量必须 ≥ 1");
        }
        if (unitPrice < 0) {
            throw new IllegalArgumentException("商品单价不能为负");
        }
        String orderNo = nextOrderNo();
        Order order = new Order(
                orderNo, buyerId.trim(),
                buyerName == null || buyerName.isBlank() ? "" : buyerName.trim(),
                recipient == null || recipient.isBlank() ? "" : recipient.trim(),
                logisticsInfo == null ? "" : logisticsInfo,
                status == null ? OrderStatus.PENDING_PAYMENT : status,
                Instant.now(),
                productId == null ? "" : productId,
                productName.trim(),
                quantity,
                Math.round(unitPrice * 100.0) / 100.0);
        return repository.save(order);
    }

    /**
     * 更新订单信息(订单状态 / 购买人 / 商品信息),返回更新后的订单。
     *
     * <ul>
     *   <li>order_no 不存在 → 抛 {@link OrderNotFoundException}(调用方转 404);</li>
     *   <li>所有字段均可选,仅在非 null 时更新(允许只改其中一个);</li>
     *   <li>product_name 非空校验、quantity ≥ 1、unit_price ≥ 0(数据层最后一道防线);</li>
     *   <li><b>显式 repository.save</b>:open-in-view=false 且本类无事务边界,
     *       只改实体字段不会自动 flush,必须 save 才能真正持久化。</li>
     * </ul>
     */
    public Order updateOrderInfo(String orderNo,
                                 OrderStatus status,
                                 String buyerId,
                                 String buyerName,
                                 String productName,
                                 Integer quantity,
                                 Double unitPrice) {
        seed();
        Order order = repository.findById(orderNo).orElse(null);
        if (order == null) {
            throw new OrderNotFoundException(orderNo);
        }
        if (status != null) {
            order.setStatus(status);
        }
        if (buyerId != null) {
            order.setBuyerId(buyerId);
        }
        if (buyerName != null) {
            order.setBuyerName(buyerName);
        }
        if (productName != null) {
            if (productName.trim().isEmpty()) {
                throw new IllegalArgumentException("product_name 不能为空");
            }
            order.setProductName(productName.trim());
        }
        if (quantity != null) {
            if (quantity < 1) {
                throw new IllegalArgumentException("quantity 必须 ≥ 1");
            }
            order.setQuantity(quantity);
        }
        if (unitPrice != null) {
            if (unitPrice < 0) {
                throw new IllegalArgumentException("unit_price 不能为负");
            }
            order.setUnitPrice(Math.round(unitPrice * 100.0) / 100.0);
        }
        return repository.save(order);
    }

    /** 订单不存在(数据层) → 控制器转 404。 */
    public static class OrderNotFoundException extends RuntimeException {
        public OrderNotFoundException(String orderNo) {
            super("订单不存在: " + orderNo);
        }
    }
}
