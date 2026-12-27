package com.roamly.trade.transaction;

import com.roamly.trade.event.TradeOrderEventStore;
import com.roamly.trade.mapper.VoucherOrderMapper;
import com.roamly.trade.security.TradeAuthorityGateway;
import com.roamly.trade.dto.VoucherOrderSnapshot;

import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import com.roamly.trade.exception.BusinessException;
import com.roamly.api.product.ProductPurchaseSnapshot;
import org.apache.seata.spring.annotation.GlobalTransactional;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import org.apache.seata.core.context.RootContext;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 在一个Seata短全局事务中完成product库存预占和trade订单/Outbox写入。 */
@Component
public class VoucherOrderTransaction {
    private final VoucherOrderMapper orders;
    private final TradeAuthorityGateway authorities;
    private final TradeOrderEventStore events;
    private final IdentifierGenerator identifiers;
    private final Clock clock;

    public VoucherOrderTransaction(VoucherOrderMapper orders, TradeAuthorityGateway authorities,
            TradeOrderEventStore events,
            IdentifierGenerator identifiers, Clock clock) {
        this.orders = orders;
        this.authorities = authorities;
        this.events = events;
        this.identifiers = identifiers;
        this.clock = clock;
    }

    @Transactional
    @GlobalTransactional(name = "roamly-create-voucher-order", timeoutMills = 10_000,
            rollbackFor = Exception.class)
    public Created create(Long userId, Long productId, ProductPurchaseSnapshot product,
            int quantity, String idempotencyKey, String fingerprint) {
        return createConfirmed(userId, productId, product, quantity, idempotencyKey, fingerprint, null);
    }

    /** 确认卡消费与库存、订单和事件处于同一事务。 */
    @Transactional
    @GlobalTransactional(name = "roamly-create-voucher-order", timeoutMills = 10_000,
            rollbackFor = Exception.class)
    public Created createConfirmed(Long userId, Long productId, ProductPurchaseSnapshot product,
            int quantity, String idempotencyKey, String fingerprint, com.roamly.trade.service.VoiceCommit action) {
        VoucherOrderSnapshot existing = orders.findByUserAndIdempotencyKey(userId, idempotencyKey);
        if (existing != null) return replay(existing, fingerprint);

        // The authoritative TIMESTAMP column stores seconds; the event must carry the same instant.
        LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
        if (!purchasable(product, now)) {
            throw BusinessException.conflict("VOUCHER_PRODUCT_NOT_AVAILABLE", "商品当前不可购买");
        }
        int maxQuantity = maxQuantity(product);
        if (quantity > maxQuantity) {
            throw BusinessException.conflict("VOUCHER_PURCHASE_LIMIT_REACHED", "超过每人限购数量");
        }
        long purchased = orders.sumNonCanceledQuantity(userId, productId);
        if (product.purchaseLimit() != null && product.purchaseLimit() > 0
                && purchased + quantity > product.purchaseLimit()) {
            throw BusinessException.conflict("VOUCHER_PURCHASE_LIMIT_REACHED", "超过每人限购数量");
        }

        long total = amount(product.priceAmount(), quantity);
        long merchantSubsidy = amount(orZero(product.merchantSubsidyAmount()), quantity);
        long platformDiscount = amount(orZero(product.platformDiscountAmount()), quantity);
        long payAmount = payable(total, merchantSubsidy, platformDiscount);
        if (action != null) action.check(payAmount, parseId(product.shopId()), product.title(), quantity);
        authorities.reserveStock(productId, quantity, product.version(), reserveKey(userId, idempotencyKey));

        long orderId = identifiers.nextId(this).longValue();
        if (action != null) action.complete(orderId);
        VoucherOrderSnapshot order = new VoucherOrderSnapshot(orderId, userId, productId,
                parseId(product.shopId()), product.title(), quantity, product.priceAmount(), total,
                merchantSubsidy, platformDiscount, payAmount, "ROAMLY", "DIRECT",
                "PENDING_PAYMENT", "NONE", now.plusMinutes(15), idempotencyKey, fingerprint,
                now, null, now, product.productType(), product.coverMediaId());
        if (orders.insert(order) != 1) {
            throw new BusinessException(500, "ORDER_CREATE_FAILED", "订单创建失败");
        }
        String xid = RootContext.getXID();
        events.appendCreated(order, authorities.requestId(), xid);
        return new Created(order, xid);
    }

    private Created replay(VoucherOrderSnapshot existing, String fingerprint) {
        if (!fingerprint.equals(existing.requestFingerprint())) {
            throw BusinessException.conflict("ORDER_IDEMPOTENCY_CONFLICT", "Idempotency-Key 已用于其他下单请求");
        }
        return new Created(existing, null);
    }

    private boolean purchasable(ProductPurchaseSnapshot product, LocalDateTime now) {
        return product != null && "APPROVED".equals(product.reviewStatus())
                && "ON_SALE".equals(product.saleStatus())
                && product.availableStock() != null && product.availableStock() > 0
                && (product.saleBeginTime() == null || !now.isBefore(product.saleBeginTime()))
                && (product.saleEndTime() == null || !now.isAfter(product.saleEndTime()));
    }

    private int maxQuantity(ProductPurchaseSnapshot product) {
        int limit = product.purchaseLimit() == null || product.purchaseLimit() <= 0
                ? 99 : product.purchaseLimit();
        return Math.min(99, Math.min(limit, product.availableStock()));
    }

    private long amount(Long unit, int quantity) {
        if (unit == null || unit < 0) {
            throw BusinessException.conflict("VOUCHER_PRICE_CHANGED", "商品价格暂不可用");
        }
        try {
            return Math.multiplyExact(unit, (long) quantity);
        } catch (ArithmeticException exception) {
            throw BusinessException.badRequest("ORDER_AMOUNT_INVALID", "订单金额超出允许范围");
        }
    }

    private long payable(long total, long merchant, long platform) {
        if (merchant < 0 || platform < 0 || merchant + platform > total) {
            throw BusinessException.badRequest("ORDER_DISCOUNT_INVALID", "商家补贴和平台优惠不能超过商品售价");
        }
        return total - merchant - platform;
    }

    private Long parseId(String value) {
        try {
            long parsed = Long.parseLong(value);
            if (parsed <= 0) throw new NumberFormatException();
            return parsed;
        } catch (NumberFormatException exception) {
            throw new BusinessException(503, "PRODUCT_AUTHORITY_UNAVAILABLE", "商品服务暂不可用");
        }
    }

    private String reserveKey(Long userId, String key) {
        return "order-reserve:" + sha256(userId + "|" + key);
    }

    /** 生成商品与数量的稳定下单请求指纹。 */
    public static String fingerprint(Long productId, int quantity) {
        return sha256(productId + "|" + quantity);
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private long orZero(Long value) { return value == null ? 0L : value; }

    public record Created(VoucherOrderSnapshot order, String xid) {}
}
