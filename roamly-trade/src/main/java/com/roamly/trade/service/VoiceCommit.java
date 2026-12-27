package com.roamly.trade.service;

import com.roamly.trade.exception.BusinessException;

import org.springframework.jdbc.core.JdbcTemplate;

/** 在原建单或取消事务内消费确认卡。任何后续失败必须一起回滚。 */
public record VoiceCommit(
        JdbcTemplate db, String actionId, long owner, long quoted, long shopId, String title, int quantity,
        AssistantLease lease, String session, long version, String epoch) {
    /** 锁内重新核对展示的内容，不能替用户接受新报价。 */
    public void check(Long actual, Long shop, String currentTitle, Integer count) {
        if (actual == null || actual != quoted || shop == null || shop != shopId
                || !title.equals(currentTitle) || count == null || count != quantity)
            throw BusinessException.conflict("VOICE_QUOTE_CHANGED", "套餐信息或价格已变，请重新选择");
    }

    /** 单次条件更新与订单同一事务，过期或被替换的卡无法写入。 */
    public void complete(long orderId) {
        int count =
                db.update(
                        """
UPDATE voice_trade_action SET status='SUCCEEDED', result_order_id=?
WHERE action_id=? AND user_id=? AND session_id=? AND context_version=? AND assistant_epoch=?
  AND status='PENDING' AND expires_at>CURRENT_TIMESTAMP
""",
                        orderId,
                        actionId,
                        owner,
                        session,
                        version,
                        epoch);
        if (count != 1) throw BusinessException.conflict("VOICE_STALE", "确认卡已失效，请重新查询");
        // 获得卡片行锁后复查门禁，等待锁时失效的凭据必须使当前订单事务回滚。
        String current = lease.current(owner, session, version);
        if (current == null) throw new BusinessException(503, "VOICE_DISABLED", "助手交易暂未开放");
        if (!current.equals(epoch)) throw BusinessException.conflict("VOICE_STALE", "确认卡已失效，请重新查询");
    }
}
