package com.roamly.trade.transaction;

import com.roamly.trade.event.TradeRedemptionEventStore;
import com.roamly.trade.repository.TradeRedemptionRepository;
import com.roamly.trade.security.TradeAuthorityGateway;

import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import com.roamly.trade.exception.BusinessException;
import com.roamly.api.finance.RedemptionRecognitionCommand;
import com.roamly.api.finance.RedemptionRecognitionReceipt;
import com.roamly.api.merchant.MerchantAuthority;
import com.roamly.api.product.ProductRedemptionSnapshot;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import org.apache.seata.core.context.RootContext;
import org.apache.seata.spring.annotation.GlobalTransactional;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 在短Seata事务中原子完成券状态、核销事实、finance账本和trade Outbox。 */
@Component
public class VoucherRedemptionTransaction {
    private final TradeRedemptionRepository repository;
    private final TradeAuthorityGateway authorities;
    private final TradeRedemptionEventStore events;
    private final IdentifierGenerator identifiers;
    private final Clock clock;

    public VoucherRedemptionTransaction(TradeRedemptionRepository repository,
            TradeAuthorityGateway authorities, TradeRedemptionEventStore events,
            IdentifierGenerator identifiers, Clock clock) {
        this.repository = repository; this.authorities = authorities; this.events = events;
        this.identifiers = identifiers; this.clock = clock;
    }

    @Transactional
    @GlobalTransactional(name = "roamly-redeem-voucher", timeoutMills = 10_000,
            rollbackFor = Exception.class)
    public Outcome redeem(long voucherId, MerchantAuthority operator,
            ProductRedemptionSnapshot product, String method, String key, String previewHash) {
        if (repository.findByPreviewHash(previewHash) != null) throw previewUsed();
        TradeRedemptionRepository.Voucher voucher = repository.lockVoucher(voucherId);
        long shopId = positive(operator.shopId(), "MERCHANT_AUTH_SERVICE_UNAVAILABLE");
        long operatorId = positive(operator.id(), "MERCHANT_AUTH_SERVICE_UNAVAILABLE");
        LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
        validate(voucher, shopId, now);
        if (product == null || positive(product.productId(), "REDEMPTION_FACT_MISSING") != voucher.productId()
                || positive(product.shopId(), "REDEMPTION_FACT_MISSING") != voucher.shopId()) {
            throw BusinessException.conflict("REDEMPTION_FACT_MISSING", "核销所需业务快照不完整");
        }
        TradeRedemptionRepository.OrderFact order = repository.findOrder(voucher.orderId());
        if (order == null) throw BusinessException.conflict("REDEMPTION_FACT_MISSING", "核销所需订单快照不存在");

        int total = Math.max(1, voucher.totalUseCount());
        int before = voucher.remainingUseCount();
        if (before < 1 || before > total) throw notRedeemable();
        int useIndex = total - before + 1;
        int eventVersion = repository.nextVoucherEventVersion(voucher.id());
        long redemptionId = identifiers.nextId(this).longValue();
        RedemptionRecognitionReceipt receipt = authorities.recognizeRedemption(
                "redemption:" + redemptionId,
                new RedemptionRecognitionCommand(Long.toString(redemptionId),
                        Long.toString(voucher.orderId()), Long.toString(voucher.id()),
                        Long.toString(voucher.shopId()), total, useIndex, voucher.saleAmount(),
                        voucher.merchantSubsidyAmount(), voucher.platformDiscountAmount(),
                        voucher.customerPaidAmount(), now));
        int after = before - 1;
        if (repository.decrementVoucher(voucher.id(), before, after, now) != 1) {
            throw BusinessException.conflict("VOUCHER_REDEMPTION_CONFLICT", "券状态已变化，请重新预览");
        }
        String cover = product.coverMediaId() == null ? null
                : "/v1/voucher-products/" + product.productId() + "/media/"
                    + product.coverMediaId() + "/content";
        var redemption = new TradeRedemptionRepository.Redemption(redemptionId, voucher.id(),
                voucher.orderId(), voucher.productId(), voucher.shopId(), operatorId,
                required(product.title()), cover, fallback(operator.shopName(), "当前门店"),
                fallback(operator.operatorName(), "商户员工"), method, null, "SUCCEEDED",
                receipt.saleAmount(), receipt.merchantSubsidyAmount(), receipt.platformDiscountAmount(),
                receipt.customerPaidAmount(), receipt.serviceFeeBaseAmount(), receipt.serviceFeeRateBps(),
                receipt.serviceFeeAmount(), receipt.estimatedIncomeAmount(), key, previewHash,
                now, null, null);
        if (repository.insert(redemption) != 1) {
            throw new BusinessException(500, "REDEMPTION_CREATE_FAILED", "核销记录创建失败");
        }
        String xid = RootContext.getXID();
        events.append(redemption, after, eventVersion, authorities.requestId(), xid);
        return new Outcome(redemption, voucher, order, after, xid);
    }

    private void validate(TradeRedemptionRepository.Voucher voucher, long shopId, LocalDateTime now) {
        if (voucher == null || voucher.shopId() != shopId) {
            throw BusinessException.notFound("VOUCHER_NOT_FOUND", "券不存在或不属于当前门店");
        }
        if (!("UNUSED".equals(voucher.status()) || "PARTIALLY_USED".equals(voucher.status()))) {
            throw notRedeemable();
        }
        if (voucher.validFrom() != null && voucher.validFrom().isAfter(now)
                || voucher.expireTime() != null && !voucher.expireTime().isAfter(now)) {
            throw BusinessException.conflict("VOUCHER_NOT_IN_VALIDITY", "券不在有效期");
        }
    }
    private long positive(String value, String code) {
        try { long id = Long.parseLong(value); if (id <= 0) throw new NumberFormatException(); return id; }
        catch (RuntimeException exception) { throw new BusinessException(503, code, "权威服务返回无效数据"); }
    }
    private String required(String value) {
        if (value == null || value.isBlank()) throw BusinessException.conflict(
                "REDEMPTION_FACT_MISSING", "核销所需商品快照不完整");
        return value;
    }
    private String fallback(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }
    private BusinessException previewUsed() {
        return BusinessException.conflict("REDEMPTION_PREVIEW_EXPIRED", "核销预览已使用，请重新预览");
    }
    private BusinessException notRedeemable() {
        return BusinessException.conflict("VOUCHER_NOT_REDEEMABLE", "券当前不可核销");
    }
    public record Outcome(TradeRedemptionRepository.Redemption redemption,
            TradeRedemptionRepository.Voucher voucher, TradeRedemptionRepository.OrderFact order,
            int remainingUseCount, String xid) {}
}
