package com.roamly.trade.controller.internal;

import com.roamly.infrastructure.security.SubscriptionProof;
import com.roamly.infrastructure.security.ServiceRequestProof;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

/** 仅返回本人可见的通知事实，不传递券码、消息正文和内部备注。 */
@Hidden
@RestController
public class SubscriptionFactsController {
    private final JdbcTemplate db;
    private final String key;
    public SubscriptionFactsController(JdbcTemplate db, @Value("${WECHAT_FACT_PUBLIC_KEY:}") String key) {
        this.db = db;
        this.key = key;
    }

    @GetMapping("/internal/v1/subscriptions/{topic}/{user}/{since}")
    public ResponseEntity<Map<String,String>> lookup(@PathVariable String topic, @PathVariable long user,
            @PathVariable long since, HttpServletRequest req) {
        String path = "/internal/v1/subscriptions/" + topic + "/" + user + "/" + since;
        if (user<=0 || since<=0 || !path.equals(req.getRequestURI()) || !"GET".equals(req.getMethod())
                || req.getQueryString()!=null || !"roamly-identity".equals(req.getHeader(ServiceRequestProof.CALLER))
                || !SubscriptionProof.accept(db, "trade", key, path, req.getHeader(ServiceRequestProof.REQUEST_ID),
                    req.getHeader("traceparent"), req.getHeader(ServiceRequestProof.TOKEN)))
            return ResponseEntity.status(403).build();
        String sql = switch (topic) {
            case "PAY" -> """
                SELECT CONCAT('pay-',id), id, id, DATE_FORMAT(payment_expire_time,'%Y-%m-%d %H:%i'), '请及时核对并完成支付'
                FROM voucher_order WHERE user_id=? AND status='PENDING_PAYMENT'
                AND payment_expire_time BETWEEN NOW()+INTERVAL 15 SECOND AND NOW()+INTERVAL 5 MINUTE
                AND UNIX_TIMESTAMP(payment_expire_time)>? ORDER BY payment_expire_time, id LIMIT 1
                """;
            case "VOUCHER" -> """
                SELECT CONCAT('voucher-',v.id), v.id, o.product_title, DATE_FORMAT(v.expire_time,'%Y-%m-%d %H:%i'), '请在有效期内使用'
                FROM user_voucher v JOIN voucher_order o ON o.id=v.order_id AND o.user_id=v.user_id
                WHERE v.user_id=? AND v.status IN ('UNUSED','PARTIALLY_USED') AND v.remaining_use_count>0
                AND (v.valid_begin_time IS NULL OR v.valid_begin_time<=NOW())
                AND v.expire_time BETWEEN NOW()+INTERVAL 15 SECOND AND NOW()+INTERVAL 1 DAY
                AND UNIX_TIMESTAMP(v.expire_time)>? ORDER BY v.expire_time, v.id LIMIT 1
                """;
            case "ORDER" -> """
                SELECT CONCAT('order-',id,'-',status), id, id, IF(status='PAID','已支付','已取消'), product_title
                FROM voucher_order WHERE user_id=? AND status IN ('PAID','CANCELED')
                AND UNIX_TIMESTAMP(IF(status='PAID',pay_time,update_time))>?
                ORDER BY IF(status='PAID',pay_time,update_time) DESC,id DESC LIMIT 1
                """;
            default -> null;
        };
        if (sql == null) return ResponseEntity.badRequest().build();
        var rows = db.query(sql, (r,i) -> Map.of("ref",r.getString(1),"target",r.getString(2),
                "serial",r.getString(3),"detail",r.getString(4),"hint",r.getString(5)),user,since);
        return ResponseEntity.ok(rows.isEmpty() ? Map.of() : rows.getFirst());
    }
}
