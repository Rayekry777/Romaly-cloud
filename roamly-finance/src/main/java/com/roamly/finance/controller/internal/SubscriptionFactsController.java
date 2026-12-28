package com.roamly.finance.controller.internal;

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
                || !SubscriptionProof.accept(db, "finance", key, path, req.getHeader(ServiceRequestProof.REQUEST_ID),
                    req.getHeader("traceparent"), req.getHeader(ServiceRequestProof.TOKEN)))
            return ResponseEntity.status(403).build();
        String sql = switch (topic) {
            case "REFUND" -> """
                SELECT CONCAT_WS('-','refund',id,decision_status,execution_status), id, order_id,
                CAST(COALESCE(approved_amount,amount)/100 AS DECIMAL(16,2)),
                CASE WHEN execution_status='SUCCESS' THEN '退款处理成功' WHEN decision_status='REJECTED' THEN '申请未通过，详见退款详情'
                ELSE '退款进度已更新，请查看详情' END
                FROM voucher_refund WHERE user_id=? AND UNIX_TIMESTAMP(COALESCE(processed_time,execution_started_time,approved_time,requested_time))>?
                ORDER BY updated_time DESC,id DESC LIMIT 1
                """;
            default -> null;
        };
        if (sql == null) return ResponseEntity.badRequest().build();
        var rows = db.query(sql, (r,i) -> Map.of("ref",r.getString(1),"target",r.getString(2),
                "serial",r.getString(3),"detail",r.getString(4),"hint",r.getString(5)),user,since);
        return ResponseEntity.ok(rows.isEmpty() ? Map.of() : rows.getFirst());
    }
}
