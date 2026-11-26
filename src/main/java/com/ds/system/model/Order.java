package com.ds.system.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * 订单数据模型(对应需求 订单号|购买人|收件人|物流信息|订单状态|商品)。
 *
 * <p>商品结构(与 Python 版一致:产品表与订单表合并,一件商品对应一个订单):
 * product_id / product_name / quantity / unit_price 直接内联在订单上;
 * item_id 为派生属性(f"{order_no}-1"),保留是为了让退货流程的 item_id 参数
 * 保持连续语义;created_at 用于"最新订单"排序。
 *
 * <p>持久化(2026-11-10):由内存 Map 迁为 JPA 实体(H2 文件库 ./data/dsdb,
 * 与 User / AuditLog 同库,ddl-auto: update 自动建表)。页面新增/编辑的订单
 * 重启后不丢。@Id 落在字段上 → Hibernate 用字段访问,getter 上的 @JsonIgnore
 * 派生属性(item_id / subtotal / total_amount)不会被当成持久化列。
 */
@Entity
@Table(name = "app_order")
public class Order {

    @Id
    @Column(length = 32, nullable = false)
    private String orderNo;
    /** 购买人 ID,用于与当前用户比对归属。 */
    @Column(length = 32, nullable = false)
    private String buyerId;
    /** 购买人姓名(展示)。 */
    @Column(length = 64)
    private String buyerName;
    /** 收件人。 */
    @Column(length = 64)
    private String recipient;
    /** 物流信息(快递公司 + 运单号 + 轨迹摘要)。 */
    @Column(length = 1024)
    private String logisticsInfo;
    /** 订单状态(枚举,按名称存库,避免枚举顺序变化导致语义漂移)。 */
    @Enumerated(EnumType.STRING)
    @Column(length = 24, nullable = false)
    private OrderStatus status = OrderStatus.PENDING_PAYMENT;
    /** 商品 ID(SKU)。 */
    @Column(length = 32)
    private String productId = "";
    /** 商品名称。 */
    @Column(length = 256)
    private String productName = "";
    /** 数量。 */
    private int quantity = 1;
    /** 下单时单价(元)。 */
    private double unitPrice = 0.0;
    /** 下单时间 = 创建时间("最新订单"排序用;新建订单取 Instant.now())。 */
    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    public Order() {
    }

    public Order(String orderNo, String buyerId, String buyerName, String recipient,
                 String logisticsInfo, OrderStatus status, Instant createdAt,
                 String productId, String productName, int quantity, double unitPrice) {
        this.orderNo = orderNo;
        this.buyerId = buyerId;
        this.buyerName = buyerName;
        this.recipient = recipient;
        this.logisticsInfo = logisticsInfo;
        this.status = status;
        this.createdAt = createdAt;
        this.productId = productId;
        this.productName = productName;
        this.quantity = quantity;
        this.unitPrice = unitPrice;
    }

    /** 商品标识(派生):一单一商品,固定为 f"{order_no}-1"。 */
    @JsonIgnore
    public String getItemId() {
        return orderNo + "-1";
    }

    /** 商品小计 = 单价 × 数量(即退款金额),保留 2 位。 */
    @JsonIgnore
    public double getSubtotal() {
        return Math.round(unitPrice * quantity * 100.0) / 100.0;
    }

    /** 订单金额(一单一商品,= 商品小计)。 */
    @JsonIgnore
    public double getTotalAmount() {
        return getSubtotal();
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

    public String getBuyerName() {
        return buyerName;
    }

    public void setBuyerName(String buyerName) {
        this.buyerName = buyerName;
    }

    public String getRecipient() {
        return recipient;
    }

    public void setRecipient(String recipient) {
        this.recipient = recipient;
    }

    public String getLogisticsInfo() {
        return logisticsInfo;
    }

    public void setLogisticsInfo(String logisticsInfo) {
        this.logisticsInfo = logisticsInfo;
    }

    public OrderStatus getStatus() {
        return status;
    }

    public void setStatus(OrderStatus status) {
        this.status = status;
    }

    public String getProductId() {
        return productId;
    }

    public void setProductId(String productId) {
        this.productId = productId;
    }

    public String getProductName() {
        return productName;
    }

    public void setProductName(String productName) {
        this.productName = productName;
    }

    public int getQuantity() {
        return quantity;
    }

    public void setQuantity(int quantity) {
        this.quantity = quantity;
    }

    public double getUnitPrice() {
        return unitPrice;
    }

    public void setUnitPrice(double unitPrice) {
        this.unitPrice = unitPrice;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }
}
