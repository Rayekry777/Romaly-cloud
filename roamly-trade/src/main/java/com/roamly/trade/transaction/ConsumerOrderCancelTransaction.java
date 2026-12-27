package com.roamly.trade.transaction;

import com.roamly.trade.client.TradeStockGateway;
import com.roamly.trade.event.TradeOrderEventStore;
import com.roamly.trade.mapper.VoucherOrderMapper;

import com.roamly.trade.exception.BusinessException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import org.apache.seata.core.context.RootContext;
import org.apache.seata.spring.annotation.GlobalTransactional;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 在短全局事务内串行裁决主动取消、支付及过期关单，状态与库存一并提交。 */
@Component
public class ConsumerOrderCancelTransaction {
    private final VoucherOrderMapper orders;
    private final TradeStockGateway stock;
    private final TradeOrderEventStore events;
    private final Clock clock;

    public ConsumerOrderCancelTransaction(VoucherOrderMapper orders, TradeStockGateway stock,
            TradeOrderEventStore events, Clock clock) {
        this.orders = orders; this.stock = stock; this.events = events; this.clock = clock;
    }

    /** 到期但尚待支付仍允许主动取消；重复调用保持原409，不再次返还库存。 */
    @Transactional
    @GlobalTransactional(name = "roamly-cancel-voucher-order", timeoutMills = 10_000, rollbackFor = Exception.class)
    public String cancel(Long orderId, Long userId, String requestId) {
        return cancelConfirmed(orderId, userId, requestId, null);
    }

    /** 确认卡消费与库存、订单和事件处于同一事务。 */
    @Transactional
    @GlobalTransactional(name = "roamly-cancel-voucher-order", timeoutMills = 10_000, rollbackFor = Exception.class)
    public String cancelConfirmed(Long orderId, Long userId, String requestId, com.roamly.trade.service.VoiceCommit action) {
        var order = orders.findOwnedForUpdate(orderId, userId);
        if (order == null) throw BusinessException.notFound("ORDER_NOT_FOUND", "订单不存在");
        if (!"PENDING_PAYMENT".equals(order.status())) {
            throw BusinessException.conflict("ORDER_STATUS_CONFLICT", "只有待支付订单可以取消");
        }
        if (action != null) {
            action.check(order.payAmount(), order.shopId(), order.productTitle(), order.quantity());
            action.complete(orderId);
        }
        if (orders.cancelIfPending(orderId, userId, LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS)) != 1) {
            throw BusinessException.conflict("ORDER_STATUS_CONFLICT", "订单状态已变化，请重试");
        }
        if (order.productId() != null) {
            stock.restoreCanceled(order.productId(), order.quantity() == null ? 1 : order.quantity(),
                    VoucherOrderExpiryTransaction.restoreKey(orderId));
        }
        String xid = RootContext.getXID();
        events.appendCanceled(order, requestId, xid);
        return xid;
    }
}
