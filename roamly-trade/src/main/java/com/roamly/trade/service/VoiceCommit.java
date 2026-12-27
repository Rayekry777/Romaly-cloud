package com.roamly.trade.service;

import com.roamly.trade.exception.BusinessException;

import org.springframework.jdbc.core.JdbcTemplate;

/** 在原建单或取消事务内消费确认卡。任何后续失败必须一起回滚。 */
public record VoiceCommit(
        JdbcTemplate db, String actionId, long owner, long quoted, long shopId, String title) {
    /** 锁内重新核对展示的内容，不能替用户接受新报价。 */
    public void check(long actual, long shop, String currentTitle) {
        if (actual != quoted || shop != shopId || !title.equals(currentTitle))
            throw BusinessException.conflict("VOICE_QUOTE_CHANGED", "套餐信息或价格已变，请重新选择");
    }

    /** 单次条件更新与订单同一事务，过期或被替换的卡无法写入。 */
    public void complete(long orderId) {
        int count =
                db.update(
                        """
UPDATE voice_trade_action SET status='SUCCEEDED', result_order_id=?
WHERE action_id=? AND user_id=? AND status='PENDING' AND expires_at>CURRENT_TIMESTAMP
""",
                        orderId,
                        actionId,
                        owner);
        if (count != 1) throw BusinessException.conflict("VOICE_STALE", "确认卡已失效，请重新查询");
    }
}
