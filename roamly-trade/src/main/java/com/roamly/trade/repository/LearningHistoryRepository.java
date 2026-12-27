package com.roamly.trade.repository;

import lombok.RequiredArgsConstructor;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;

/** 本人近期已履约消费，只投影固定类别和时间。 */
@Repository
@RequiredArgsConstructor
public class LearningHistoryRepository {
    private final JdbcTemplate jdbc;

    public record Use(String category, long at) {}

    /** 以当前核销和退款事实为准，重复读取不会累加权重。 */
    public List<Use> recent(long uid) {
        // 按用户索引收窄后再关联券和核销；同一订单多张券、多次核销都只算一次。
        return jdbc
                .query(
                        """
                SELECT o.id,MAX(r.product_title),MAX(r.shop_name),MAX(r.redeemed_time)
                FROM voucher_order o
                JOIN user_voucher v ON v.order_id=o.id AND v.user_id=o.user_id
                JOIN voucher_redemption r ON r.voucher_id=v.id AND r.order_id=o.id
                WHERE o.user_id=? AND o.status IN ('PAID','COMPLETED') AND o.pay_time IS NOT NULL
                  AND o.after_sale_status NOT IN ('REFUNDING','REFUNDED','APPROVED','UNDER_REVIEW','APPLYING')
                  AND v.status IN ('USED','PARTIALLY_USED') AND v.refund_time IS NULL
                  AND r.status='SUCCEEDED' AND r.reversed_time IS NULL AND r.redeemed_time>=?
                GROUP BY o.id ORDER BY MAX(r.redeemed_time) DESC,o.id DESC LIMIT 100
                """,
                        (r, i) ->
                                new Use(
                                        category(r.getString(2) + " " + r.getString(3)),
                                        r.getTimestamp(4).getTime()),
                        uid,
                        new java.sql.Timestamp(
                                System.currentTimeMillis()
                                        - java.time.Duration.ofDays(180).toMillis()))
                .stream()
                .filter(use -> use.category() != null)
                .toList();
    }

    private static final List<String> CATEGORIES =
            List.of(
                    "面食", "火锅", "烧烤", "咖啡", "甜品", "小吃", "奶茶", "西餐", "川菜", "健身", "电影", "正餐", "休闲娱乐",
                    "亲子", "桌游", "运动", "手作", "烘焙", "茶饮", "中餐");

    /** 仅以固定类别归纳，不将商户原文用作模型指令或私有偏好。 */
    public static String category(String title) {
        if (title == null) return null;
        for (String category : CATEGORIES) if (title.contains(category)) return category;
        if (title.matches(
                ".*(拉面|拌面|牛肉面|面馆|面条|[面麵]庄|油泼面|刀削面|臊子面|面皮|饺子|水饺|片儿川|鳝面|面片|小笼|灌汤包|凉皮|肉夹馍|泡馍).*"))
            return "面食";
        if (title.matches(".*(串串|涮肉|锅底|麻辣锅).*")) return "火锅";
        if (title.matches(".*(蛋糕|冰淇淋|甜点|绿豆糕|桂花酥|甜食|酸奶|定胜糕).*")) return "甜品";
        if (title.matches(".*(影院|影城).*")) return "电影";
        if (title.matches(".*(牛排|披萨|意式).*")) return "西餐";
        if (title.matches(".*(拿铁|美式咖啡|卡布奇诺|奶咖).*")) return "咖啡";
        if (title.matches(".*(炭烤|烤羊肉|烤肉|烤串).*")) return "烧烤";
        if (title.matches(".*(盖碗茶|明前龙井|功夫茶).*")) return "茶饮";
        if (title.matches(".*(麻辣烫|酿皮).*")) return "小吃";
        if (title.matches(".*(西湖醋鱼|龙井虾仁|东坡肉|手抓羊肉|糊牛肉|退骨牛肉|葫芦鸡).*")) return "中餐";
        return null;
    }
}
