package com.roamly.trade.service;

import com.roamly.trade.event.TradeRedemptionEventStore;
import com.roamly.trade.repository.RedemptionPreviewStore;
import com.roamly.trade.repository.TradeRedemptionRepository;
import com.roamly.trade.security.TradeAuthorityGateway;
import com.roamly.trade.transaction.VoucherRedemptionTransaction;

import com.roamly.trade.dto.VoucherRedemptionConfirmDTO;
import com.roamly.trade.exception.BusinessException;
import com.roamly.trade.vo.RedemptionIncomeBreakdownVO;
import com.roamly.trade.vo.VoucherRedemptionVO;
import com.roamly.api.merchant.MerchantAuthority;
import com.roamly.api.product.ProductRedemptionSnapshot;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

/** 商户核销确认编排；公开幂等重放不再次读取或消费预览令牌。 */
@Service
public class VoucherRedemptionConfirmationService {
    private final TradeRedemptionRepository repository;
    private final RedemptionPreviewStore previews;
    private final TradeAuthorityGateway authorities;
    private final VoucherRedemptionTransaction transaction;
    private final TradeRedemptionEventStore events;

    public VoucherRedemptionConfirmationService(TradeRedemptionRepository repository,
            RedemptionPreviewStore previews, TradeAuthorityGateway authorities,
            VoucherRedemptionTransaction transaction, TradeRedemptionEventStore events) {
        this.repository = repository; this.previews = previews; this.authorities = authorities;
        this.transaction = transaction; this.events = events;
    }

    public VoucherRedemptionVO confirm(String key, VoucherRedemptionConfirmDTO request) {
        if (key == null || !key.matches("[A-Za-z0-9._:-]{8,128}")) {
            throw BusinessException.badRequest("IDEMPOTENCY_KEY_INVALID", "Idempotency-Key 格式无效");
        }
        MerchantAuthority operator = authorities.requireMerchantOperator();
        long shopId = parse(operator.shopId());
        TradeRedemptionRepository.Redemption replay = repository.findByShopAndKey(shopId, key);
        if (replay != null) return view(replay, repository.findVoucher(replay.voucherId()),
                repository.findOrder(replay.orderId()));

        RedemptionPreviewStore.Context preview = previews.require(request.previewToken());
        if (!operator.shopId().equals(preview.shopId()) || !operator.id().equals(preview.accountId())) {
            throw new BusinessException(403, "REDEMPTION_PREVIEW_FORBIDDEN", "核销预览不属于当前操作人");
        }
        String previewHash = sha256(request.previewToken());
        if (repository.findByPreviewHash(previewHash) != null) throw previewUsed();
        ProductRedemptionSnapshot product = authorities.redemptionProduct(preview.voucherId() > 0
                ? productId(preview.voucherId()) : -1L);
        try {
            VoucherRedemptionTransaction.Outcome outcome = transaction.redeem(preview.voucherId(),
                    operator, product, preview.method(), key, previewHash);
            events.markGlobalCommitted(outcome.xid());
            previews.consume(request.previewToken());
            return view(outcome.redemption(), outcome.voucher(), outcome.order(), outcome.remainingUseCount());
        } catch (RuntimeException exception) {
            if (!causedByDataIntegrity(exception)) throw exception;
            TradeRedemptionRepository.Redemption winner = repository.findByShopAndKey(shopId, key);
            if (winner != null) return view(winner, repository.findVoucher(winner.voucherId()),
                    repository.findOrder(winner.orderId()));
            if (repository.findByPreviewHash(previewHash) != null) throw previewUsed();
            throw exception;
        }
    }

    private long productId(long voucherId) {
        TradeRedemptionRepository.Voucher voucher = repository.findVoucher(voucherId);
        if (voucher == null) throw BusinessException.notFound("VOUCHER_NOT_FOUND", "券不存在");
        return voucher.productId();
    }
    VoucherRedemptionVO view(TradeRedemptionRepository.Redemption redemption,
            TradeRedemptionRepository.Voucher voucher, TradeRedemptionRepository.OrderFact order) {
        int remaining = voucher == null ? 0 : voucher.remainingUseCount();
        return view(redemption, voucher, order, remaining);
    }
    VoucherRedemptionVO view(TradeRedemptionRepository.Redemption redemption,
            TradeRedemptionRepository.Voucher voucher, TradeRedemptionRepository.OrderFact order,
            int remaining) {
        if (voucher == null || order == null) throw BusinessException.conflict(
                "REDEMPTION_FACT_MISSING", "核销记录关联快照不完整");
        var income = new RedemptionIncomeBreakdownVO(redemption.saleAmount(),
                redemption.merchantSubsidyAmount(), redemption.platformDiscountAmount(),
                redemption.customerPaidAmount(), redemption.serviceFeeBaseAmount(),
                redemption.serviceFeeRateBps(), redemption.serviceFeeAmount(),
                redemption.estimatedIncomeAmount());
        return new VoucherRedemptionVO(Long.toString(redemption.id()), Long.toString(redemption.voucherId()),
                Long.toString(redemption.orderId()), Long.toString(redemption.productId()),
                Long.toString(redemption.shopId()), Long.toString(redemption.operatorId()),
                redemption.status(), "REVERSED".equals(redemption.status()) ? "核销已撤销" : "可撤销核销",
                1, remaining, voucher.voucherCode(), redemption.productTitle(), redemption.productCover(),
                redemption.shopName(), redemption.operatorName(), redemption.method(), redemption.merchantNote(),
                income, "SUCCEEDED".equals(redemption.status()), "SUCCEEDED".equals(redemption.status()),
                null, order.orderSource(), order.dealChannel(), order.promoterRole(), order.promoterName(),
                order.contentAddress(), order.orderTime(), order.paidTime(), redemption.redeemedTime(),
                redemption.reversedTime(), redemption.reversalReason());
    }
    private long parse(String value) {
        try { long id = Long.parseLong(value); if (id <= 0) throw new NumberFormatException(); return id; }
        catch (RuntimeException exception) {
            throw new BusinessException(503, "MERCHANT_AUTH_SERVICE_UNAVAILABLE", "商户认证服务暂不可用");
        }
    }
    private BusinessException previewUsed() {
        return BusinessException.conflict("REDEMPTION_PREVIEW_EXPIRED", "核销预览已使用，请重新预览");
    }
    private boolean causedByDataIntegrity(Throwable failure) {
        for (Throwable current = failure; current != null && current != current.getCause();
                current = current.getCause()) {
            if (current instanceof DataIntegrityViolationException) return true;
        }
        return false;
    }
    static String sha256(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException exception) { throw new IllegalStateException(exception); }
    }
}
