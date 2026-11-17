package com.roamly.trade.transaction;

import com.roamly.trade.client.TradeStockGateway;
import com.roamly.trade.event.TradeOrderEventStore;
import com.roamly.trade.mapper.VoucherOrderMapper;
import com.roamly.trade.repository.TradeOrderEventConsumptionStore;
import com.roamly.trade.dto.VoucherOrderSnapshot;

import com.roamly.trade.exception.BusinessException;
import com.roamly.api.event.DomainEvent;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.HexFormat;
import org.apache.seata.core.context.RootContext;
import org.apache.seata.spring.annotation.GlobalTransactional;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 在一个Seata短全局事务中原子完成trade关单、product返库和关单Outbox。 */
@Component
public class VoucherOrderExpiryTransaction {
    private final VoucherOrderMapper orders;
    private final TradeStockGateway stock;
    private final TradeOrderEventStore events;
    private final TradeOrderEventConsumptionStore consumptions;

    public VoucherOrderExpiryTransaction(VoucherOrderMapper orders, TradeStockGateway stock,
            TradeOrderEventStore events, TradeOrderEventConsumptionStore consumptions) {
        this.orders = orders;
        this.stock = stock;
        this.events = events;
        this.consumptions = consumptions;
    }

    /** 仅当订单仍待支付且已过期时关单；支付竞态获胜时不执行返库。 */
    @Transactional
    @GlobalTransactional(name = "roamly-expire-voucher-order", timeoutMills = 10_000,
            rollbackFor = Exception.class)
    public Closed close(VoucherOrderSnapshot candidate, LocalDateTime now) {
        if (candidate == null || candidate.id() == null || candidate.productId() == null) {
            throw new BusinessException(500, "ORDER_EXPIRY_DATA_INVALID", "过期订单数据不完整");
        }
        if (orders.closeIfExpired(candidate.id(), now) != 1) return null;
        int quantity = candidate.quantity() == null ? 1 : candidate.quantity();
        String requestId = stock.restore(candidate.productId(), quantity, restoreKey(candidate.id()));
        String xid = RootContext.getXID();
        events.appendClosed(candidate, requestId, xid);
        return new Closed(candidate.id(), xid);
    }

    /** Claims the delayed event before applying its order transition in the same trade transaction. */
    @Transactional
    @GlobalTransactional(name = "roamly-delay-expire-voucher-order", timeoutMills = 10_000,
            rollbackFor = Exception.class)
    public ScheduledClose closeScheduled(DomainEvent event, VoucherOrderSnapshot candidate,
            LocalDateTime now) {
        if (!consumptions.record(event)) return new ScheduledClose(ScheduledOutcome.DUPLICATE, null);
        if (candidate == null || orders.closeIfExpired(candidate.id(), now) != 1) {
            return new ScheduledClose(ScheduledOutcome.TERMINAL, null);
        }
        int quantity = candidate.quantity() == null ? 1 : candidate.quantity();
        String requestId = stock.restore(candidate.productId(), quantity, restoreKey(candidate.id()));
        String xid = RootContext.getXID();
        events.appendClosed(candidate, requestId, xid);
        return new ScheduledClose(ScheduledOutcome.CLOSED, xid);
    }

    /** 返回同订单关单路径共享的库存返还幂等键。 */
    public static String restoreKey(Long orderId) {
        try {
            byte[] value = MessageDigest.getInstance("SHA-256")
                    .digest(orderId.toString().getBytes(StandardCharsets.UTF_8));
            return "order-expiry-restore:" + HexFormat.of().formatHex(value);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    public record Closed(Long orderId, String xid) {}

    public record ScheduledClose(ScheduledOutcome outcome, String xid) {}

    public enum ScheduledOutcome { CLOSED, TERMINAL, DUPLICATE }
}
