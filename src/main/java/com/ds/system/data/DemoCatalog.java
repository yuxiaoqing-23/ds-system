package com.ds.system.data;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 商品 / 物流 demo 目录(各 20 条):订单管理「新增订单」弹层两个下拉框的数据来源。
 *
 * <p>为什么放后端目录而不是前端写死:创建订单时后端按 product_id /
 * logistics_id 反查商品名称、单价与物流文案,不信任前端传来的名称/价格
 * (防伪造订单金额)。前端只提交 ID,后端握有唯一事实来源。
 *
 * <p>这两份目录是<b>静态演示数据</b>,不是持久化实体:订单落库时把查到的
 * product_id / product_name / unit_price / logistics_info 快照进 app_order,
 * 之后改目录不影响历史订单(与「产品表合并进订单表」的设计一致)。
 */
@Component
public class DemoCatalog {

    /** 商品选项:SKU / 名称 / 单价 / 分类。 */
    public record ProductOption(String productId, String productName,
                                double unitPrice, String category) {
    }

    /** 物流选项:编号 / 快递公司 / 运单号 / 完整物流文案(存进订单)。 */
    public record LogisticsOption(String logisticsId, String carrier,
                                  String trackingNo, String logisticsInfo) {
    }

    private static final List<ProductOption> PRODUCTS = List.of(
            new ProductOption("SKU-10086", "索尼 WH-1000XM5 无线降噪耳机", 2099.00, "数码"),
            new ProductOption("SKU-10023", "Apple iPhone 15 Pro 硅胶手机壳", 89.00, "配件"),
            new ProductOption("SKU-10241", "小米 Redmi Book 14 笔记本电脑", 3899.00, "电脑"),
            new ProductOption("SKU-10317", "罗技 MX Master 3S 无线鼠标", 649.00, "配件"),
            new ProductOption("SKU-10008", "Anker 65W 氮化镓充电器", 129.00, "配件"),
            new ProductOption("SKU-30001", "三只松鼠 每日坚果大礼包", 139.00, "食品"),
            new ProductOption("SKU-30002", "膳魔师 不锈钢真空保温杯", 99.00, "家居"),
            new ProductOption("SKU-30010", "Apple MacBook Air 13 M4 笔记本电脑", 12999.00, "电脑"),
            new ProductOption("SKU-20091", "华为 WATCH GT4 智能手表", 1488.00, "数码"),
            new ProductOption("SKU-20055", "飞利浦 HX6807 电动牙刷", 399.00, "家电"),
            new ProductOption("SKU-20112", "耐克 Air Zoom Pegasus 40 跑步鞋", 899.00, "运动"),
            new ProductOption("SKU-40001", "米家 空气净化器 4 Pro", 1499.00, "家电"),
            new ProductOption("SKU-40002", "Kindle Paperwhite 5 电子书阅读器", 1099.00, "数码"),
            new ProductOption("SKU-40003", "罗技 C920x 高清网络摄像头", 459.00, "配件"),
            new ProductOption("SKU-40004", "西部数据 1TB 移动固态硬盘", 799.00, "存储"),
            new ProductOption("SKU-40005", "雅诗兰黛 小棕瓶精华 50ml", 980.00, "美妆"),
            new ProductOption("SKU-40006", "迪卡侬 20L 户外双肩包", 129.00, "运动"),
            new ProductOption("SKU-40007", "星巴克 精品咖啡豆 250g", 118.00, "食品"),
            new ProductOption("SKU-40008", "索尼 PlayStation 5 无线游戏手柄", 519.00, "数码"),
            new ProductOption("SKU-40009", "无印良品 亚麻四件套", 699.00, "家居"));

    private static final List<LogisticsOption> LOGISTICS = List.of(
            new LogisticsOption("LOG01", "顺丰快递", "SF1234567890", "顺丰快递 SF1234567890,包裹已到达北京朝阳集散点"),
            new LogisticsOption("LOG02", "中通快递", "ZT9876543210", "中通快递 ZT9876543210,驿站代收,取件码 A-2071"),
            new LogisticsOption("LOG03", "京东物流", "JD8899001", "京东物流 JD8899001,正在从上海分拨中心发往北京"),
            new LogisticsOption("LOG04", "圆通快递", "YT5566778", "圆通快递 YT5566778,已揽收,离开杭州转运中心"),
            new LogisticsOption("LOG05", "韵达快递", "YD7788990", "韵达快递 YD7788990,已放入小区快递柜,请 24 小时内取出"),
            new LogisticsOption("LOG06", "申通快递", "ST3344556", "申通快递 ST3344556,已从上海分拨中心发出"),
            new LogisticsOption("LOG07", "顺丰速运", "SF7766554", "顺丰速运 SF7766554,已到达北京海淀营业点"),
            new LogisticsOption("LOG08", "京东快递", "JD555666777", "京东快递 JD555666777,快递员张师傅 138****0000 正在派送"),
            new LogisticsOption("LOG09", "顺丰快递", "SF7788990", "顺丰快递 SF7788990,已到达广州天河集散点"),
            new LogisticsOption("LOG10", "德邦快递", "DB20261001", "德邦快递 DB20261001,大件已装车,预计明日送达"),
            new LogisticsOption("LOG11", "极兔速递", "JT8899123", "极兔速递 JT8899123,已到达深圳龙岗网点"),
            new LogisticsOption("LOG12", "邮政 EMS", "EM1122334", "邮政 EMS EM1122334,包裹已交寄,等待揽收"),
            new LogisticsOption("LOG13", "百世快递", "BS5566778", "百世快递 BS5566778,运输中,已离开武汉分拨中心"),
            new LogisticsOption("LOG14", "菜鸟直送", "CN9988776", "菜鸟直送 CN9988776,已到达杭州萧山配送站"),
            new LogisticsOption("LOG15", "顺丰冷链", "SFCL20261001", "顺丰冷链 SFCL20261001,生鲜专线运输中,温控正常"),
            new LogisticsOption("LOG16", "中通快运", "ZTKY7788991", "中通快运 ZTKY7788991,已到达成都双流分拨中心"),
            new LogisticsOption("LOG17", "京东特快", "JDTX5566123", "京东特快 JDTX5566123,已出库,正在装车"),
            new LogisticsOption("LOG18", "圆通速递", "YT20261002", "圆通速递 YT20261002,包裹已到达南京江宁网点"),
            new LogisticsOption("LOG19", "顺丰标快", "SF20261003", "顺丰标快 SF20261003,运输中,预计今晚送达"),
            new LogisticsOption("LOG20", "EMS 经济", "EM20261004", "EMS 经济 EM20261004,已离开西安邮件处理中心"));

    public List<ProductOption> products() {
        return PRODUCTS;
    }

    public List<LogisticsOption> logistics() {
        return LOGISTICS;
    }

    /** 按 SKU 反查商品(创建订单时后端据此定名称/单价)。 */
    public ProductOption findProduct(String productId) {
        if (productId == null) {
            return null;
        }
        for (ProductOption p : PRODUCTS) {
            if (p.productId().equalsIgnoreCase(productId.trim())) {
                return p;
            }
        }
        return null;
    }

    /** 按编号反查物流(创建订单时后端据此定物流文案)。 */
    public LogisticsOption findLogistics(String logisticsId) {
        if (logisticsId == null) {
            return null;
        }
        for (LogisticsOption l : LOGISTICS) {
            if (l.logisticsId().equalsIgnoreCase(logisticsId.trim())) {
                return l;
            }
        }
        return null;
    }

    /** 下拉选项出参(键显式 snake_case,与全局 Jackson 命名策略一致)。 */
    public List<Map<String, Object>> productsAsOptions() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (ProductOption p : PRODUCTS) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("product_id", p.productId());
            m.put("product_name", p.productName());
            m.put("unit_price", p.unitPrice());
            m.put("category", p.category());
            out.add(m);
        }
        return out;
    }

    /** 物流下拉选项出参(带完整 logistics_info,前端只展示 carrier+运单号)。 */
    public List<Map<String, Object>> logisticsAsOptions() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (LogisticsOption l : LOGISTICS) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("logistics_id", l.logisticsId());
            m.put("carrier", l.carrier());
            m.put("tracking_no", l.trackingNo());
            m.put("logistics_info", l.logisticsInfo());
            out.add(m);
        }
        return out;
    }
}
