package com.roamly.trade;

import java.time.Clock;
import java.time.LocalDateTime;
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

    public record ScanResult(int scanned, int closed, int retained) {}
}
