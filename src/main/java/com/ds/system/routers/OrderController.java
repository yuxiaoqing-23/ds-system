package com.ds.system.routers;

import com.ds.system.auth.CurrentUser;
import com.ds.system.auth.RequireAdmin;
import com.ds.system.core.Desensitize;
import com.ds.system.data.DemoCatalog;
import com.ds.system.data.OrderStore;
import com.ds.system.data.ReturnStore;
import com.ds.system.data.UserStore;
import com.ds.system.model.Order;
import com.ds.system.model.OrderStatus;
import com.ds.system.model.ReturnApplication;
import com.ds.system.model.ReturnStatus;
import com.ds.system.model.User;
import com.ds.system.model.UserContext;
import com.ds.system.tools.OrderQueryCache;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;

/**
 * 订单管理 + 售后单管理路由(需登录),对齐 Python 版 app.routers.order_router。
 *
 * <p>背景:这两个菜单用于<b>数据可视化 + 验证 agent 交互</b>——在页面上直接看全量
 * 订单、改订单状态/购买人/商品信息,然后立刻去和 agent 对话验证行为(如把订单改给
 * bob,alice 再查应被归属校验拒绝;提交退货后订单状态应变为「退货中」)。
 *
 * <p>接口:
 * <ul>
 *   <li>GET  /api/orders            订单列表(全字段,商品内联在订单上),
 *       支持 user_id / status 筛选,按下单时间倒序;</li>
 *   <li>GET  /api/orders/options    下拉选项:订单状态枚举 + 可选购买人 +
 *       20 个商品 / 20 条物流 demo 数据(编辑与新增订单共用);</li>
 *   <li>POST /api/orders           新增订单:单号后台按最大号+1 生成,
 *       下单时间 = 创建时刻,商品/物流按 ID 从 DemoCatalog 反查;</li>
 *   <li>PUT  /api/orders/{order_no} 编辑订单:订单状态 | 购买人 | 商品信息;</li>
 *   <li>GET  /api/returns           售后单列表(全字段),支持 buyer_id 筛选;</li>
 *   <li>GET  /api/returns/options   下拉选项:售后单状态枚举(审核用);</li>
 *   <li>PUT  /api/returns/{application_no}  审核售后单:修改售后单状态。</li>
 * </ul>
 *
 * <p>编辑订单约束(与 Python 版一致):
 * <ul>
 *   <li>status 必须是 OrderStatus 枚举值之一(否则 400,并提示可选值);</li>
 *   <li>buyer_id 必须是已存在用户(否则 400,防止造出孤儿订单);</li>
 *   <li>商品信息:product_name 非空、quantity ≥ 1、unit_price ≥ 0(否则 400);</li>
 *   <li>编辑成功后<b>失效该订单的工具缓存</b>,否则 agent 命中旧缓存,验证失真。</li>
 * </ul>
 *
 * <p>审核售后单约束:status 必须是 ReturnStatus 枚举值之一;终态(审核通过/已拒绝)
 * 不可再改(数据层状态机防回退,400 并说明)。待审核只能审核一次;售后单到达
 * 「审核通过」时由 MemoEventPublisher 异步向 ls-quickstart 发布记忆事件。
 *
 * <p>角色权限(2026-10-20 引入):列表/筛选/下拉对全部登录用户开放(普通用户只读),
 * 两个写接口(编辑订单 / 审核售后单)加 {@link com.ds.system.auth.RequireAdmin}——
 * 普通用户调 write 接口得 403(与智能体侧工具权限过滤同一套角色体系)。
 */
@RestController
@RequestMapping("/api")
public class OrderController {

    private static final Logger log = LoggerFactory.getLogger(OrderController.class);

    private final OrderStore orderStore;
    private final ReturnStore returnStore;
    private final UserStore userStore;
    private final OrderQueryCache orderQueryCache;
    private final DemoCatalog demoCatalog;

    public OrderController(OrderStore orderStore,
                           ReturnStore returnStore,
                           UserStore userStore,
                           OrderQueryCache orderQueryCache,
                           DemoCatalog demoCatalog) {
        this.orderStore = orderStore;
        this.returnStore = returnStore;
        this.userStore = userStore;
        this.orderQueryCache = orderQueryCache;
        this.demoCatalog = demoCatalog;
    }

    // ---------- 出参模型 ----------

    /** 订单全字段(商品已内联:一件商品对应一个订单)。 */
    public static class OrderOut {
        public String orderNo;
        public String buyerId;
        public String buyerName;
        public String recipient;
        public String logisticsInfo;
        public String status;
        public java.time.Instant createdAt;
        public Double totalAmount;
        public String itemId;
        public String productId;
        public String productName;
        public Integer quantity;
        public Double unitPrice;
        public Double subtotal;
    }

    public static class OrderPage {
        public final int total;
        public final List<OrderOut> items;

        public OrderPage(List<OrderOut> items) {
            this.total = items.size();
            this.items = items;
        }
    }

    /** 售后单全字段(对应 ReturnApplication 所有字段)。 */
    public static class ReturnOut {
        public String applicationNo;
        public String orderNo;
        public String buyerId;
        public String itemId;
        public String productName;
        public String reason;
        public String refundMethod;
        public Double refundAmount;
        public String status;
        public java.time.Instant createdAt;
    }

    public static class ReturnPage {
        public final int total;
        public final List<ReturnOut> items;

        public ReturnPage(List<ReturnOut> items) {
            this.total = items.size();
            this.items = items;
        }
    }

    /** 编辑订单入参:字段均可选,但至少传一个(见 editOrder 校验)。 */
    public static class OrderUpdate {
        public String status;
        public String buyerId;
        public String buyerName;
        public String productName;
        @Min(value = 1, message = "商品数量必须 ≥ 1")
        public Integer quantity;
        public Double unitPrice;
    }

    /** 审核售后单入参:只改状态(如 待审核 → 审核通过)。 */
    public static class ReturnUpdate {
        @NotBlank(message = "售后单状态不能为空")
        public String status;
    }

    /**
     * 新建订单入参(2026-11-10):只提交 ID 与数量,商品名称/单价/物流文案
     * 一律由后端按 DemoCatalog 反查(防伪造金额);order_no / created_at
     * 由后台生成(最大单号+1 / 当前时刻),前端不传也不接受。
     */
    public static class OrderCreate {
        /** 购买人 ID(必须是已存在用户)。 */
        public String buyerId;
        /** 商品 SKU(取自 /api/orders/options 的 products)。 */
        public String productId;
        /** 物流编号(取自 /api/orders/options 的 logistics)。 */
        public String logisticsId;
        /** 数量,默认 1。 */
        public Integer quantity;
        /** 收件人,留空取购买人姓名。 */
        public String recipient;
        /** 订单状态,留空取「待付款」。 */
        public String status;
    }

    // ---------- 订单接口 ----------

    @GetMapping("/orders/options")
    public Map<String, Object> orderOptions(@CurrentUser UserContext current) {
        List<String> statuses = new ArrayList<>();
        for (OrderStatus s : OrderStatus.values()) {
            statuses.add(s.value);
        }
        List<Map<String, String>> buyers = new ArrayList<>();
        for (User u : userStore.allUsers()) {
            Map<String, String> b = new LinkedHashMap<>();
            b.put("user_id", u.getUserId());
            b.put("user_name", u.getUsername());
            buyers.add(b);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("statuses", statuses);
        out.put("buyers", buyers);
        // 新增订单弹层两个下拉框的数据来源(各 20 条 demo 数据)
        out.put("products", demoCatalog.productsAsOptions());
        out.put("logistics", demoCatalog.logisticsAsOptions());
        return out;
    }

    @GetMapping("/orders")
    public OrderPage listOrders(@RequestParam(value = "user_id", required = false) String userId,
                                @RequestParam(value = "status", required = false) String status,
                                @CurrentUser UserContext current) {
        List<Order> orders = orderStore.listAllOrders();
        if (userId != null && !userId.isBlank()) {
            orders.removeIf(o -> !o.getBuyerId().equals(userId));
        }
        if (status != null && !status.isBlank()) {
            OrderStatus wanted = parseOrderStatus(status);
            orders.removeIf(o -> o.getStatus() != wanted);
        }
        List<OrderOut> items = new ArrayList<>();
        for (Order o : orders) {
            items.add(toOrderOut(o));
        }
        return new OrderPage(items);
    }

    /**
     * 新建订单(仅管理员):
     * order_no = 当前最大订单号 + 1;created_at = 创建时刻(下单时间即创建时间);
     * 商品名称/单价按 product_id 反查,物流文案按 logistics_id 反查,
     * 两项都是 DemoCatalog 的 20 条 demo 数据,前端无法伪造金额。
     */
    @RequireAdmin
    @PostMapping("/orders")
    public OrderOut createOrder(@RequestBody OrderCreate body,
                                @CurrentUser UserContext current) {
        if (body == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请求体不能为空");
        }

        // ---- 购买人(必须是已存在用户,姓名取用户表用户名)----
        String buyerId = body.buyerId == null ? "" : body.buyerId.trim();
        if (buyerId.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "购买人ID不能为空");
        }
        User user = userStore.getUserById(buyerId);
        if (user == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "购买人ID不存在: " + buyerId + "(请从下拉框选择)");
        }
        String buyerName = user.getUsername();

        // ---- 商品(下拉值来自 products;后端反查名称与单价)----
        DemoCatalog.ProductOption product = demoCatalog.findProduct(body.productId);
        if (product == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "商品ID不存在: " + body.productId + "(请从商品下拉框选择)");
        }

        // ---- 物流(下拉值来自 logistics;后端反查完整物流文案)----
        DemoCatalog.LogisticsOption logistics = demoCatalog.findLogistics(body.logisticsId);
        if (logistics == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "物流编号不存在: " + body.logisticsId + "(请从物流下拉框选择)");
        }

        int quantity = body.quantity == null ? 1 : body.quantity;
        if (quantity < 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "商品数量必须 ≥ 1");
        }
        OrderStatus status = (body.status == null || body.status.isBlank())
                ? OrderStatus.PENDING_PAYMENT : parseOrderStatus(body.status);
        String recipient = (body.recipient == null || body.recipient.isBlank())
                ? buyerName : body.recipient.trim();

        Order order = orderStore.create(buyerId, buyerName, recipient,
                logistics.logisticsInfo(), status, product.productId(),
                product.productName(), quantity, product.unitPrice());
        log.info("[订单管理] 新增订单 | order_no={} | buyer={}({}) | 商品={}({}) x{} | "
                        + "物流={} | status={} | 操作人={}",
                order.getOrderNo(), buyerName, buyerId, product.productName(),
                product.productId(), quantity, logistics.logisticsId(),
                status.value, current.getUserId());
        return toOrderOut(order);
    }

    @RequireAdmin
    @PutMapping("/orders/{orderNo}")
    public OrderOut editOrder(@PathVariable("orderNo") String orderNo,
                              @RequestBody OrderUpdate body,
                              @CurrentUser UserContext current) {
        if (body.status == null && body.buyerId == null && body.buyerName == null
                && body.productName == null && body.quantity == null && body.unitPrice == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "没有需要更新的字段(可选: status / buyer_id / buyer_name / product_name / quantity / unit_price)");
        }

        // ---- 订单状态 ----
        OrderStatus status = null;
        if (body.status != null) {
            status = parseOrderStatus(body.status);
        }

        // ---- 购买人 ----
        String buyerId = null;
        String buyerName = null;
        if (body.buyerId != null) {
            buyerId = body.buyerId.trim();
            if (buyerId.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "购买人ID不能为空");
            }
            User user = userStore.getUserById(buyerId);
            if (user == null) {
                StringBuilder known = new StringBuilder();
                for (User u : userStore.allUsers()) {
                    if (known.length() > 0) {
                        known.append(" / ");
                    }
                    known.append(u.getUsername()).append("=").append(u.getUserId());
                }
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "购买人ID不存在: " + buyerId + "(可选: " + known + ")");
            }
            // buyer_name 缺省取用户表用户名;显式传入则覆盖(需非空)
            if (body.buyerName == null) {
                buyerName = user.getUsername();
            } else {
                buyerName = body.buyerName.trim();
                if (buyerName.isEmpty()) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "购买人姓名不能为空");
                }
            }
        } else if (body.buyerName != null) {
            // 只改姓名(不改归属):允许,但姓名不能为空
            buyerName = body.buyerName.trim();
            if (buyerName.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "购买人姓名不能为空");
            }
        }

        // ---- 商品信息(产品表合并后内联在订单上)----
        String productName = null;
        if (body.productName != null) {
            productName = body.productName.trim();
            if (productName.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "商品名称不能为空");
            }
        }
        if (body.quantity != null && body.quantity < 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "商品数量必须 ≥ 1");
        }
        if (body.unitPrice != null && body.unitPrice < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "商品单价不能为负");
        }

        // ---- 落库(订单不存在 → 404)----
        Order order;
        try {
            order = orderStore.updateOrderInfo(orderNo, status, buyerId, buyerName,
                    productName, body.quantity, body.unitPrice);
        } catch (OrderStore.OrderNotFoundException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "订单不存在: " + orderNo);
        }

        // ---- 失效工具缓存:否则 agent 命中旧缓存,验证失真 ----
        int dropped = orderQueryCache.invalidateOrder(orderNo);
        log.info("[订单管理] 编辑订单 | order_no={} | status={} | buyer={}({}) | 商品={} x{} | 缓存失效={} 条 | 操作人={}",
                orderNo, order.getStatus().value, order.getBuyerName(), order.getBuyerId(),
                order.getProductName(), order.getQuantity(), dropped, current.getUserId());
        return toOrderOut(order);
    }

    // ---------- 售后单接口 ----------

    @GetMapping("/returns/options")
    public Map<String, Object> returnOptions(@CurrentUser UserContext current) {
        List<String> statuses = new ArrayList<>();
        for (ReturnStatus s : ReturnStatus.values()) {
            statuses.add(s.value);
        }
        return Map.of("statuses", statuses);
    }

    @GetMapping("/returns")
    public ReturnPage listReturns(@RequestParam(value = "buyer_id", required = false) String buyerId,
                                  @CurrentUser UserContext current) {
        List<ReturnApplication> apps = returnStore.listAllReturns();
        if (buyerId != null && !buyerId.isBlank()) {
            apps.removeIf(a -> !a.getBuyerId().equals(buyerId));
        }
        List<ReturnOut> items = new ArrayList<>();
        for (ReturnApplication a : apps) {
            items.add(toReturnOut(a));
        }
        return new ReturnPage(items);
    }

    @RequireAdmin
    @PutMapping("/returns/{applicationNo}")
    public ReturnOut editReturn(@PathVariable("applicationNo") String applicationNo,
                                @RequestBody ReturnUpdate body,
                                @CurrentUser UserContext current) {
        ReturnStatus status = ReturnStatus.of(body.status.trim());
        if (status == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "无效的售后单状态: " + body.status + "(可选: " + ReturnStatus.options() + ")");
        }
        ReturnApplication app;
        try {
            app = returnStore.updateReturnStatus(applicationNo, status);
        } catch (ReturnStore.ApplicationNotFoundException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "售后单不存在: " + applicationNo);
        } catch (IllegalStateException e) {
            // 终态防回退:数据层状态机抛的业务错误 → 400 带原因
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
        log.info("[售后单管理] 审核售后单 | application_no={} | 新状态={} | 操作人={}",
                applicationNo, app.getStatus().value, current.getUserId());
        return toReturnOut(app);
    }

    // ---------- 内部转换 ----------

    private static OrderOut toOrderOut(Order order) {
        OrderOut out = new OrderOut();
        out.orderNo = order.getOrderNo();
        out.buyerId = order.getBuyerId();
        out.buyerName = order.getBuyerName();
        out.recipient = order.getRecipient();
        out.logisticsInfo = order.getLogisticsInfo();
        out.status = order.getStatus().value;
        out.createdAt = order.getCreatedAt();
        out.totalAmount = order.getTotalAmount();
        out.itemId = order.getItemId();
        out.productId = order.getProductId();
        out.productName = order.getProductName();
        out.quantity = order.getQuantity();
        out.unitPrice = order.getUnitPrice();
        out.subtotal = order.getSubtotal();
        return out;
    }

    private static ReturnOut toReturnOut(ReturnApplication app) {
        ReturnOut out = new ReturnOut();
        out.applicationNo = app.getApplicationNo();
        out.orderNo = app.getOrderNo();
        out.buyerId = app.getBuyerId();
        out.itemId = app.getItemId();
        out.productName = app.getProductName();
        out.reason = app.getReason();
        out.refundMethod = app.getRefundMethod();
        out.refundAmount = app.getRefundAmount();
        out.status = app.getStatus().value;
        out.createdAt = app.getCreatedAt();
        return out;
    }

    /** 解析订单状态;非法值 400 并提示可选值(防脏数据静默通过)。 */
    private static OrderStatus parseOrderStatus(String value) {
        try {
            return OrderStatus.of(value.trim());
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "无效的订单状态: " + value + "(可选: " + OrderStatus.options() + ")");
        }
    }
}
