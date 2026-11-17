package com.roamly.trade.service;

import com.roamly.trade.dto.VoucherOrderSnapshot;

import com.roamly.trade.event.TradeOrderEventStore;
import com.roamly.trade.mapper.VoucherOrderMapper;
import com.roamly.trade.transaction.VoucherOrderExpiryTransaction;

import com.roamly.api.event.DomainEvent;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/** 分批补偿过期待支付订单，单笔失败不会阻断后续订单。 */
@Slf4j
@Service
public class VoucherOrderExpiryService {
    private static final int BATCH_SIZE = 100;
    private final VoucherOrderMapper orders;
    private final VoucherOrderExpiryTransaction transaction;
    private final TradeOrderEventStore events;
    private final Clock clock;

    public VoucherOrderExpiryService(VoucherOrderMapper orders,
            VoucherOrderExpiryTransaction transaction, TradeOrderEventStore events, Clock clock) {
        this.orders = orders;
        this.transaction = transaction;
        this.events = events;
        this.clock = clock;
    }

    /** 扫描一个有限批次，每笔订单通过独立全局事务关单并返库。 */
    public ScanResult scanBatch() {
        LocalDateTime now = LocalDateTime.now(clock);
        var candidates = orders.findExpiredPending(now, BATCH_SIZE);
        int closed = 0;
        int retained = 0;
        for (VoucherOrderSnapshot candidate : candidates) {
            try {
                VoucherOrderExpiryTransaction.Closed result = transaction.close(candidate, now);
                if (result == null) continue;
                closed++;
                try {
                    events.markGlobalCommitted(result.xid());
                } catch (RuntimeException exception) {
                    log.warn("[订单过期] 全局提交后的Outbox状态待后台恢复，orderId={}，failureType={}",
                            result.orderId(), exception.getClass().getSimpleName());
                }
            } catch (RuntimeException exception) {
                retained++;
                log.warn("[订单过期] 关单返库失败并保留重试，orderId={}，failureType={}",
                        candidate.id(), exception.getClass().getSimpleName());
            }
        }
        return new ScanResult(candidates.size(), closed, retained);
    }

    /** Handles one broker-delivered close command while preserving the database expiry timestamp as authority. */
    public ScheduledResult closeScheduled(DomainEvent event, Long orderId, LocalDateTime deliverAt) {
        LocalDateTime now = LocalDateTime.now(clock);
        VoucherOrderSnapshot candidate = orders.findById(orderId);
        if (candidate != null && "PENDING_PAYMENT".equals(candidate.status())) {
            if (candidate.paymentExpireTime() == null
                    || !candidate.paymentExpireTime().truncatedTo(ChronoUnit.SECONDS)
                            .equals(deliverAt.truncatedTo(ChronoUnit.SECONDS))) {
                throw new IllegalArgumentException("Delayed close timestamp differs from the order authority");
            }
            if (now.isBefore(candidate.paymentExpireTime())) return ScheduledResult.NOT_DUE;
        }
        VoucherOrderExpiryTransaction.ScheduledClose result =
                transaction.closeScheduled(event, candidate, now);
        if (result.outcome() == VoucherOrderExpiryTransaction.ScheduledOutcome.CLOSED) {
            try {
                events.markGlobalCommitted(result.xid());
            } catch (RuntimeException exception) {
                log.warn("[订单延迟关单] 全局提交后的Outbox状态待后台恢复，orderId={}，failureType={}",
                        orderId, exception.getClass().getSimpleName());
            }
            return ScheduledResult.CLOSED;
        }
        return result.outcome() == VoucherOrderExpiryTransaction.ScheduledOutcome.DUPLICATE
                ? ScheduledResult.DUPLICATE : ScheduledResult.TERMINAL;
    }

    public record ScanResult(int scanned, int closed, int retained) {}

    public enum ScheduledResult { CLOSED, TERMINAL, DUPLICATE, NOT_DUE }
}
