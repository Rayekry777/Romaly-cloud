package com.roamly.trade.service;

import com.roamly.trade.event.TradeRedemptionEventStore;
import com.roamly.trade.repository.TradeRedemptionRepository;
import com.roamly.trade.security.TradeAuthorityGateway;
import com.roamly.trade.transaction.VoucherRedemptionReversalTransaction;

import com.roamly.trade.dto.VoucherRedemptionReversalDTO;
import com.roamly.trade.exception.BusinessException;
import com.roamly.trade.vo.VoucherRedemptionVO;
import com.roamly.api.merchant.MerchantAuthority;
import org.springframework.stereotype.Service;

/** 商户撤销编排；已撤销记录直接返回，避免重复恢复券次数和账本。 */
@Service
public class VoucherRedemptionReversalService {
    private final TradeRedemptionRepository repository;
    private final TradeAuthorityGateway authorities;
    private final VoucherRedemptionReversalTransaction transaction;
    private final VoucherRedemptionConfirmationService views;
    private final TradeRedemptionEventStore events;

    public VoucherRedemptionReversalService(TradeRedemptionRepository repository,
            TradeAuthorityGateway authorities, VoucherRedemptionReversalTransaction transaction,
            VoucherRedemptionConfirmationService views, TradeRedemptionEventStore events) {
        this.repository = repository;
        this.authorities = authorities;
        this.transaction = transaction;
        this.views = views;
        this.events = events;
    }

    public VoucherRedemptionVO reverse(long redemptionId, String key,
            VoucherRedemptionReversalDTO request) {
        if (redemptionId < 1) {
            throw BusinessException.badRequest("INVALID_REDEMPTION_ID", "redemptionId无效");
        }
        if (key == null || !key.matches("[A-Za-z0-9._:-]{8,128}")) {
            throw BusinessException.badRequest("IDEMPOTENCY_KEY_INVALID", "Idempotency-Key 格式无效");
        }
        MerchantAuthority operator = authorities.requireMerchantOperator();
        if ("VERIFIER".equals(operator.role())) {
            throw new BusinessException(403, "REDEMPTION_REVERSAL_FORBIDDEN", "核销员无权撤销");
        }
        long shopId = positive(operator.shopId());
        TradeRedemptionRepository.Redemption current = repository.findById(redemptionId);
        if (current == null || current.shopId() != shopId) {
            throw BusinessException.notFound("REDEMPTION_NOT_FOUND", "核销记录不存在");
        }
        if (!"SUCCEEDED".equals(current.status())) {
            return views.view(current, repository.findVoucher(current.voucherId()),
                    repository.findOrder(current.orderId()));
        }
        VoucherRedemptionReversalTransaction.Outcome outcome = transaction.reverse(
                redemptionId, operator, request.reason());
        if (outcome.changed()) events.markGlobalCommitted(outcome.xid());
        return views.view(outcome.redemption(), outcome.voucher(), outcome.order(),
                outcome.remainingUseCount());
    }

    private long positive(String value) {
        try {
            long id = Long.parseLong(value);
            if (id < 1) throw new NumberFormatException();
            return id;
        } catch (RuntimeException exception) {
            throw new BusinessException(503, "MERCHANT_AUTH_SERVICE_UNAVAILABLE", "商户认证服务暂不可用");
        }
    }
}
