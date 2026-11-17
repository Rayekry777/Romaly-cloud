package com.roamly.finance.repository;

import com.roamly.api.finance.RedemptionFinancialContext;
import com.roamly.api.finance.RedemptionFinancialReference;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

/** 一条有界SQL读取finance权威事实，保留最新退款与历史退款两种口径。 */
@Repository
public class RedemptionFinancialContextRepository {
    private final JdbcTemplate jdbc;
    private final JsonMapper json = JsonMapper.builder().build();
    public RedemptionFinancialContextRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** 使用字符串ID JSON参数保持Long精度，缺失事实仍按请求顺序返回全false上下文。 */
    public List<RedemptionFinancialContext> find(List<RedemptionFinancialReference> items) {
        return jdbc.query("""
                WITH requested AS (
                    SELECT item.position_no,item.redemption_id,item.voucher_id
                    FROM JSON_TABLE(?, '$[*]' COLUMNS (
                        position_no FOR ORDINALITY,
                        redemption_id BIGINT PATH '$.redemptionId',
                        voucher_id BIGINT PATH '$.voucherId'
                    )) AS item
                ), ranked_refunds AS (
                    SELECT i.voucher_id,r.id,r.status,r.execution_status,
                           ROW_NUMBER() OVER (PARTITION BY i.voucher_id ORDER BY r.id DESC) AS position_no,
                           MAX(CASE WHEN r.status='SUCCEEDED' OR r.execution_status IN ('SUCCESS','SUCCEEDED')
                                    THEN 1 ELSE 0 END) OVER (PARTITION BY i.voucher_id) AS any_succeeded
                    FROM voucher_refund r JOIN voucher_refund_item i ON i.refund_id=r.id
                    WHERE i.voucher_id IN (SELECT voucher_id FROM requested)
                )
                SELECT p.redemption_id,p.voucher_id,r.id AS refund_id,
                       COALESCE(r.status='SUCCEEDED' OR r.execution_status IN ('SUCCESS','SUCCEEDED'),0) AS latest_refunded,
                       COALESCE(r.status IN ('REQUESTED','PROCESSING') OR
                                r.execution_status IN ('NOT_STARTED','WAITING_EXECUTION','PROCESSING'),0) AS latest_active,
                       COALESCE(r.any_succeeded,0) AS any_succeeded,
                       EXISTS(SELECT 1 FROM settlement_item si JOIN fund_ledger_entry le ON le.id=si.ledger_entry_id
                              WHERE le.business_event_id=CONCAT('REDEMPTION-',p.redemption_id)) AS settled
                FROM requested p LEFT JOIN ranked_refunds r ON r.voucher_id=p.voucher_id AND r.position_no=1
                ORDER BY p.position_no
                """,(row,index) -> new RedemptionFinancialContext(row.getString("redemption_id"),row.getString("voucher_id"),
                row.getString("refund_id"),row.getBoolean("latest_refunded"),row.getBoolean("latest_active"),
                row.getBoolean("any_succeeded"),row.getBoolean("settled")),json.writeValueAsString(items));
    }
}
