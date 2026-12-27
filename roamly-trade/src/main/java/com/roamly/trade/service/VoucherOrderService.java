package com.roamly.trade.service;

import com.roamly.trade.dto.VoucherOrderSnapshot;

import com.roamly.trade.event.TradeOrderEventStore;
import com.roamly.trade.mapper.VoucherOrderMapper;
import com.roamly.trade.security.TradeAuthorityGateway;
import com.roamly.trade.transaction.VoucherOrderTransaction;

import com.roamly.trade.exception.BusinessException;
import com.roamly.trade.vo.VoucherOrderVO;
import com.roamly.api.product.ProductPurchaseSnapshot;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

/** 编排消费者会话、用户商品锁、权威快照和短全局下单事务。 */
@Slf4j
@Service
public class VoucherOrderService {
    private final TradeAuthorityGateway authorities;
    private final VoucherOrderMapper orders;
    private final VoucherOrderLock lock;
    private final VoucherOrderTransaction transaction;
    private final TradeOrderEventStore events;

    public VoucherOrderService(TradeAuthorityGateway authorities, VoucherOrderMapper orders,
            VoucherOrderLock lock, VoucherOrderTransaction transaction, TradeOrderEventStore events) {
        this.authorities = authorities;
        this.orders = orders;
        this.lock = lock;
        this.transaction = transaction;
        this.events = events;
    }

    public VoucherOrderVO create(Long productId, int quantity, String idempotencyKey) {
        return create(productId, quantity, idempotencyKey, null);
    }

    /** 语音与普通下单共用用户商品锁和成功回放。 */
    public VoucherOrderVO create(Long productId, int quantity, String idempotencyKey, VoiceCommit action) {
        Long userId = parseUserId(authorities.requireConsumer().id());
        String fingerprint = VoucherOrderTransaction.fingerprint(productId, quantity);
        return lock.execute(userId, productId,
                () -> createLocked(userId, productId, quantity, idempotencyKey, fingerprint, action));
    }

    private VoucherOrderVO createLocked(Long userId, Long productId, int quantity,
            String key, String fingerprint, VoiceCommit action) {
        VoucherOrderSnapshot existing = orders.findByUserAndIdempotencyKey(userId, key);
        if (existing != null) return toVo(enrich(replay(existing, fingerprint)));

        ProductPurchaseSnapshot product = authorities.product(productId);
        authorities.requireActiveShopForOrder(product.shopId());
        VoucherOrderTransaction.Created created;
        try {
            created = action == null ? transaction.create(userId, productId, product, quantity, key, fingerprint)
                    : transaction.createConfirmed(userId, productId, product, quantity, key, fingerprint, action);
        } catch (DuplicateKeyException exception) {
            VoucherOrderSnapshot concurrent = orders.findByUserAndIdempotencyKey(userId, key);
            if (concurrent == null) throw exception;
            return toVo(enrich(replay(concurrent, fingerprint)));
        }
        try {
            events.markGlobalCommitted(created.xid());
        } catch (RuntimeException exception) {
            log.warn("[团购下单] 全局提交后的Outbox状态待后台恢复，orderId={}，failureType={}",
                    created.order().id(), exception.getClass().getSimpleName());
        }
        return toVo(created.order());
    }

    private VoucherOrderSnapshot replay(VoucherOrderSnapshot order, String fingerprint) {
        if (!fingerprint.equals(order.requestFingerprint())) {
            throw BusinessException.conflict("ORDER_IDEMPOTENCY_CONFLICT", "Idempotency-Key 已用于其他下单请求");
        }
        return order;
    }

    /** 单体重放会从当前商品事实补齐只展示的券型与封面，不改写订单金额快照。 */
    private VoucherOrderSnapshot enrich(VoucherOrderSnapshot order) {
        ProductPurchaseSnapshot product = authorities.product(order.productId());
        return new VoucherOrderSnapshot(order.id(), order.userId(), order.productId(), order.shopId(),
                order.productTitle(), order.quantity(), order.unitPrice(), order.totalAmount(),
                order.merchantSubsidyAmount(), order.platformDiscountAmount(), order.payAmount(),
                order.orderSource(), order.dealChannel(), order.status(), order.afterSaleStatus(),
                order.paymentExpireTime(), order.idempotencyKey(), order.requestFingerprint(),
                order.createTime(), order.payTime(), order.updateTime(), product.productType(),
                product.coverMediaId());
    }

    private VoucherOrderVO toVo(VoucherOrderSnapshot order) {
        String cover = order.coverMediaId() == null ? null
                : "/v1/voucher-products/" + order.productId() + "/media/"
                        + order.coverMediaId() + "/content";
        String label = switch (order.productType() == null ? "" : order.productType()) {
            case "PACKAGE" -> "套餐券";
            case "CASH" -> "代金券";
            case "DISCOUNT" -> "折扣券";
            case "MULTI_USE" -> "次卡";
            default -> order.productType();
        };
        return new VoucherOrderVO(order.id().toString(), order.id().toString(), order.userId().toString(),
                order.shopId().toString(), order.productId().toString(), order.productTitle(),
                order.quantity(), order.unitPrice(), order.totalAmount(), order.merchantSubsidyAmount(),
                order.platformDiscountAmount(), order.payAmount(), order.status(), order.createTime(),
                order.payTime(), "CANCELED".equals(order.status()) ? order.updateTime() : null,
                order.paymentExpireTime(), cover, order.productType(), label, order.orderSource(),
                order.dealChannel(), null, null, null);
    }

    private Long parseUserId(String value) {
        try {
            long id = Long.parseLong(value);
            if (id <= 0) throw new NumberFormatException();
            return id;
        } catch (NumberFormatException exception) {
            throw new BusinessException(503, "CONSUMER_AUTH_SERVICE_UNAVAILABLE", "消费者认证服务暂不可用");
        }
    }
}
