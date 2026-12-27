package com.roamly.trade.service;

import com.roamly.trade.event.TradeOrderEventStore;
import com.roamly.trade.security.TradeAuthorityGateway;
import com.roamly.trade.transaction.ConsumerOrderCancelTransaction;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/** 主动取消先校验实时消费者身份，提交后的Outbox确认失败交给恢复任务。 */
@Service @Slf4j
public class ConsumerOrderCancelService {
    private final TradeAuthorityGateway authority;
    private final ConsumerOrderCancelTransaction transaction;
    private final TradeOrderEventStore events;

    public ConsumerOrderCancelService(TradeAuthorityGateway authority, ConsumerOrderCancelTransaction transaction,
            TradeOrderEventStore events) {
        this.authority = authority; this.transaction = transaction; this.events = events;
    }

    /** 只有全局事务成功返回才确认事件；确认故障不能把已提交取消伪装成失败。 */
    public void cancel(Long orderId) {
        cancel(orderId, null);
    }

    /** 将卡片交给订单事务，沿用原有事件确认。 */
    public void cancel(Long orderId, VoiceCommit action) {
        Long userId = Long.valueOf(authority.requireConsumer().id());
        String xid = action == null ? transaction.cancel(orderId, userId, authority.requestId())
                : transaction.cancelConfirmed(orderId, userId, authority.requestId(), action);
        try { events.markGlobalCommitted(xid); }
        catch (RuntimeException exception) {
            log.warn("[主动取消] 全局提交后的Outbox待恢复，orderId={}，failureType={}",
                    orderId, exception.getClass().getSimpleName());
        }
    }
}
