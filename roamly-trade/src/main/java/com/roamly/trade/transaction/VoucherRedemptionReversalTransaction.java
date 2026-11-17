package com.roamly.trade.transaction;

import com.roamly.trade.event.TradeRedemptionEventStore;
import com.roamly.trade.repository.TradeRedemptionRepository;
import com.roamly.trade.security.TradeAuthorityGateway;

import com.roamly.trade.exception.BusinessException;
import com.roamly.api.finance.RedemptionReversalCommand;
import com.roamly.api.merchant.MerchantAuthority;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import org.apache.seata.core.context.RootContext;
import org.apache.seata.spring.annotation.GlobalTransactional;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 在短Seata事务中原子恢复券次数、撤销核销事实并追加finance反向账本。 */
@Component
public class VoucherRedemptionReversalTransaction {
    private final TradeRedemptionRepository repository;
    private final TradeAuthorityGateway authorities;
    private final TradeRedemptionEventStore events;
    private final Clock clock;

    public VoucherRedemptionReversalTransaction(TradeRedemptionRepository repository,
            TradeAuthorityGateway authorities, TradeRedemptionEventStore events, Clock clock) {
        this.repository = repository;
        this.authorities = authorities;
        this.events = events;
        this.clock = clock;
    }

    @Transactional
    @GlobalTransactional(name = "roamly-reverse-redemption", timeoutMills = 10_000,
            rollbackFor = Exception.class)
    public Outcome reverse(long redemptionId, MerchantAuthority operator, String reason) {
        long shopId = positive(operator.shopId());
        long operatorId = positive(operator.id());
        TradeRedemptionRepository.Redemption redemption = repository.lockById(redemptionId);
        if (redemption == null || redemption.shopId() != shopId) {
            throw BusinessException.notFound("REDEMPTION_NOT_FOUND", "核销记录不存在");
        }
        TradeRedemptionRepository.Voucher voucher = repository.lockVoucher(redemption.voucherId());
        TradeRedemptionRepository.OrderFact order = repository.findOrder(redemption.orderId());
        if (voucher == null || order == null || voucher.orderId() != redemption.orderId()
                || voucher.shopId() != redemption.shopId()) {
            throw BusinessException.conflict("REDEMPTION_FACT_MISSING", "核销记录关联快照不完整");
        }
        if (!"SUCCEEDED".equals(redemption.status())) {
            return new Outcome(redemption, voucher, order, voucher.remainingUseCount(), null, false);
        }
        int total = Math.max(1, voucher.totalUseCount());
        int before = voucher.remainingUseCount();
        if (before < 0 || before >= total
                || !("USED".equals(voucher.status()) || "PARTIALLY_USED".equals(voucher.status()))) {
            throw BusinessException.conflict("VOUCHER_REDEMPTION_CONFLICT", "券状态已变化，不能撤销");
        }
        int after = before + 1;
        int eventVersion = repository.nextVoucherEventVersion(voucher.id());
        LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
        authorities.reverseRedemption("reversal:" + redemption.id(),
                new RedemptionReversalCommand(Long.toString(redemption.id()),
                        Long.toString(redemption.orderId()), Long.toString(redemption.voucherId()),
                        Long.toString(redemption.shopId()), now));
        String restoredStatus = after == total ? "UNUSED" : "PARTIALLY_USED";
        if (repository.restoreVoucher(voucher.id(), before, after, restoredStatus, now) != 1
                || repository.reverse(redemption.id(), operatorId, reason, now) != 1) {
            throw BusinessException.conflict("VOUCHER_REDEMPTION_CONFLICT", "核销状态已变化，不能撤销");
        }
        TradeRedemptionRepository.Redemption reversed = repository.findById(redemption.id());
        String xid = RootContext.getXID();
        events.appendReversed(reversed, after, eventVersion, authorities.requestId(), xid);
        return new Outcome(reversed, voucher, order, after, xid, true);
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

    public record Outcome(TradeRedemptionRepository.Redemption redemption,
            TradeRedemptionRepository.Voucher voucher, TradeRedemptionRepository.OrderFact order,
            int remainingUseCount, String xid, boolean changed) {}
}
