package com.roamly.support.controller.internal;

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
                || !SubscriptionProof.accept(db, "support", key, path, req.getHeader(ServiceRequestProof.REQUEST_ID),
                    req.getHeader("traceparent"), req.getHeader(ServiceRequestProof.TOKEN)))
            return ResponseEntity.status(403).build();
        String sql = switch (topic) {
            case "SUPPORT" -> """
                SELECT CONCAT('reply-',m.id), t.id, t.ticket_no, DATE_FORMAT(m.create_time,'%Y-%m-%d %H:%i'), ''
                FROM customer_service_ticket t JOIN customer_service_message m ON t.id=m.ticket_id
                WHERE t.applicant_type='CONSUMER' AND t.applicant_id=? AND m.sender_type='ADMIN' AND m.visibility='PUBLIC'
                AND UNIX_TIMESTAMP(m.create_time)>? ORDER BY m.create_time DESC,m.id DESC LIMIT 1
                """;
            default -> null;
        };
        if (sql == null) return ResponseEntity.badRequest().build();
        var rows = db.query(sql, (r,i) -> Map.of("ref",r.getString(1),"target",r.getString(2),
                "serial",r.getString(3),"detail",r.getString(4),"hint",r.getString(5)),user,since);
        return ResponseEntity.ok(rows.isEmpty() ? Map.of() : rows.getFirst());
    }
}
