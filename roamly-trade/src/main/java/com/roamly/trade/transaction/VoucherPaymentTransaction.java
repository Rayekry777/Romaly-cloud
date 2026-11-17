package com.roamly.trade.transaction;

import com.roamly.trade.event.TradeOrderEventStore;
import com.roamly.trade.mapper.VoucherOrderMapper;
import com.roamly.trade.security.TradeAuthorityGateway;
import com.roamly.trade.service.TradeVoucherIssuer;
import com.roamly.trade.dto.VoucherOrderSnapshot;

import com.roamly.trade.exception.BusinessException;
import com.roamly.api.finance.PaymentCaptureReceipt;
import com.roamly.api.product.ProductPurchaseSnapshot;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import org.apache.seata.core.context.RootContext;
import org.apache.seata.spring.annotation.GlobalTransactional;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 在一个Seata短全局事务中提交支付、订单、用户券、销量、账本和Outbox。 */
@Component
public class VoucherPaymentTransaction {
    private final VoucherOrderMapper orders;
    private final TradeAuthorityGateway authorities;
    private final TradeVoucherIssuer vouchers;
    private final TradeOrderEventStore events;
    private final Clock clock;

    public VoucherPaymentTransaction(VoucherOrderMapper orders, TradeAuthorityGateway authorities,
            TradeVoucherIssuer vouchers, TradeOrderEventStore events, Clock clock) {
        this.orders = orders;
        this.authorities = authorities;
        this.vouchers = vouchers;
        this.events = events;
        this.clock = clock;
    }

    /** 串行裁决支付和关单；任一远端或本地分支失败时全部回滚。 */
    @Transactional
    @GlobalTransactional(name = "roamly-pay-voucher-order", timeoutMills = 10_000,
            rollbackFor = Exception.class)
    public Outcome pay(long orderId, long userId, String scenario, String resolutionKey,
            ProductPurchaseSnapshot product) {
        VoucherOrderSnapshot order = orders.findOwnedForUpdate(orderId, userId);
        if (order == null) throw BusinessException.notFound("ORDER_NOT_FOUND", "订单不存在");
        var resolution = authorities.resolvePayment(orderId, resolutionKey);
        if (resolution.resolved()) return new Outcome(resolution.payment(), order, null);

        LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
        if (!"PENDING_PAYMENT".equals(order.status())) {
            throw BusinessException.conflict("ORDER_STATUS_CONFLICT", "订单当前不可支付");
        }
        if (order.paymentExpireTime() != null && !order.paymentExpireTime().isAfter(now)) {
            throw BusinessException.conflict("ORDER_PAYMENT_EXPIRED", "订单支付已超时");
        }

        PaymentCaptureReceipt payment = authorities.capturePayment(order, scenario, resolutionKey, now);
        if (!"SUCCEEDED".equals(payment.status())) return new Outcome(payment, order, RootContext.getXID());
        if (product == null || !order.productId().toString().equals(product.productId())) {
            throw new BusinessException(500, "VOUCHER_PRODUCT_MISSING", "订单商品不存在");
        }
        if (orders.markPaid(order.id(), now) != 1) {
            throw BusinessException.conflict("ORDER_STATUS_CONFLICT", "订单状态已变化，请重试");
        }
        VoucherOrderSnapshot paid = paid(order, now);
        boolean issued = vouchers.issue(paid, product, now);
        if (issued) {
            authorities.confirmSold(order.productId(), quantity(order), "payment-sold-" + order.id());
        }
        String xid = RootContext.getXID();
        events.appendPaid(paid, payment, authorities.requestId(), xid);
        return new Outcome(payment, paid, xid);
    }

    private int quantity(VoucherOrderSnapshot order) {
        return order.quantity() == null || order.quantity() < 1 ? 1 : order.quantity();
    }

    private VoucherOrderSnapshot paid(VoucherOrderSnapshot order, LocalDateTime now) {
        return new VoucherOrderSnapshot(order.id(), order.userId(), order.productId(), order.shopId(),
                order.productTitle(), order.quantity(), order.unitPrice(), order.totalAmount(),
                order.merchantSubsidyAmount(), order.platformDiscountAmount(), order.payAmount(),
                order.orderSource(), order.dealChannel(), "PAID", order.afterSaleStatus(),
                order.paymentExpireTime(), order.idempotencyKey(), order.requestFingerprint(),
                order.createTime(), now, now, order.productType(), order.coverMediaId());
    }

    /** 全局事务返回的支付和订单权威结果。 */
    public record Outcome(PaymentCaptureReceipt payment, VoucherOrderSnapshot order, String xid) {}
}
