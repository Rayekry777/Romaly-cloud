package com.roamly.trade.transaction;

import com.roamly.trade.event.TradeAuditEventStore;
import com.roamly.trade.repository.RedemptionNoteRepository;

import com.roamly.trade.exception.BusinessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 备注更新与成功审计同一本地事务；失败审计在回滚后独立追加。 */
@Service
public class RedemptionNoteTransaction {
    private final RedemptionNoteRepository repository;
    private final TradeAuditEventStore events;

    public RedemptionNoteTransaction(RedemptionNoteRepository repository, TradeAuditEventStore events) {
        this.repository = repository; this.events = events;
    }

    /** 本事务只锁核销行、改备注和追加Outbox，不访问远端或重新判断资金规则。 */
    @Transactional
    public void update(long id, long shopId, String actorId, String note, String traceId) {
        if (!repository.lock(id, shopId)) throw BusinessException.notFound("REDEMPTION_NOT_FOUND", "核销记录不存在");
        repository.update(id, shopId, note);
        events.appendNote(actorId, id, "SUCCEEDED", note == null ? "备注已清空" : "备注已更新", traceId);
    }

    /** 与单体afterCompletion语义一致，独立保存失败事实；调用方保留原业务异常。 */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void failed(long id, String actorId, String traceId) {
        events.appendNote(actorId, id, "FAILED", "业务事务已回滚", traceId);
    }
}
