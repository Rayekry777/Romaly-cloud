package com.roamly.finance.service;

import com.roamly.finance.exception.FinanceBusinessException;
import com.roamly.finance.repository.FinanceRedemptionRepository;

import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import com.roamly.api.finance.RedemptionRecognitionCommand;
import com.roamly.api.finance.RedemptionRecognitionReceipt;
import com.roamly.api.finance.RedemptionReversalCommand;
import com.roamly.api.finance.RedemptionReversalReceipt;
import com.roamly.infrastructure.event.JdbcCommandDeduplication;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import org.apache.seata.core.context.RootContext;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;

/** 幂等计算单次核销分摊，并在Seata分支内追加收入与服务费账本。 */
@Service
public class FinanceRedemptionCommandService {
    private static final String RECOGNIZE_COMMAND = "REDEMPTION_RECOGNIZE";
    private static final String REVERSE_COMMAND = "REDEMPTION_REVERSE";
    private static final int DEFAULT_SERVICE_FEE_RATE_BPS = 500;
    private final FinanceRedemptionRepository redemptions;
    private final JdbcCommandDeduplication commands;
    private final IdentifierGenerator identifiers;
    private final JsonMapper json;

    @Autowired
    public FinanceRedemptionCommandService(FinanceRedemptionRepository redemptions,
            JdbcTemplate jdbc, PlatformTransactionManager transactions,
            IdentifierGenerator identifiers, JsonMapper json) {
        this(redemptions, new JdbcCommandDeduplication(jdbc, transactions), identifiers, json);
    }

    FinanceRedemptionCommandService(FinanceRedemptionRepository redemptions,
            JdbcCommandDeduplication commands, IdentifierGenerator identifiers, JsonMapper json) {
        this.redemptions = redemptions;
        this.commands = commands;
        this.identifiers = identifiers;
        this.json = json;
    }

    /** 核销收入必须加入trade发起的全局事务；同键重放返回首次计算快照。 */
    public RedemptionRecognitionReceipt recognize(String caller, String idempotencyKey,
            RedemptionRecognitionCommand request) {
        long redemptionId = identifier(request.redemptionId(), "redemptionId");
        long orderId = identifier(request.orderId(), "orderId");
        long voucherId = identifier(request.voucherId(), "voucherId");
        long shopId = identifier(request.shopId(), "shopId");
        if (request.useIndex() > request.totalUseCount()) {
            throw new FinanceBusinessException(400, "INVALID_REDEMPTION_USE_INDEX", "核销次数无效");
        }
        requireGlobalTransaction();
        String fingerprint = sha256(String.join("|", request.redemptionId(), request.orderId(),
                request.voucherId(), request.shopId(), request.totalUseCount().toString(),
                request.useIndex().toString(), request.saleAmount().toString(),
                request.merchantSubsidyAmount().toString(), request.platformDiscountAmount().toString(),
                request.customerPaidAmount().toString()));
        try {
            var result = commands.execute(caller, RECOGNIZE_COMMAND, idempotencyKey, fingerprint,
                    () -> json.valueToTree(recognizeNew(redemptionId, orderId, voucherId,
                            shopId, request)));
            return json.treeToValue(result, RedemptionRecognitionReceipt.class);
        } catch (JdbcCommandDeduplication.FingerprintConflict exception) {
            throw FinanceBusinessException.conflict("REDEMPTION_IDEMPOTENCY_CONFLICT",
                    "幂等键已用于不同核销请求");
        }
    }

    /** 校验退款和结算边界后，按原不可变账本等额追加核销反向分录。 */
    public RedemptionReversalReceipt reverse(String caller, String idempotencyKey,
            RedemptionReversalCommand request) {
        long redemptionId = identifier(request.redemptionId(), "redemptionId");
        long orderId = identifier(request.orderId(), "orderId");
        long voucherId = identifier(request.voucherId(), "voucherId");
        long shopId = identifier(request.shopId(), "shopId");
        requireGlobalTransaction();
        String fingerprint = sha256(String.join("|", request.redemptionId(), request.orderId(),
                request.voucherId(), request.shopId()));
        try {
            var result = commands.execute(caller, REVERSE_COMMAND, idempotencyKey, fingerprint,
                    () -> json.valueToTree(reverseNew(redemptionId, orderId, voucherId,
                            shopId, request)));
            return json.treeToValue(result, RedemptionReversalReceipt.class);
        } catch (JdbcCommandDeduplication.FingerprintConflict exception) {
            throw FinanceBusinessException.conflict("REDEMPTION_REVERSAL_IDEMPOTENCY_CONFLICT",
                    "幂等键已用于不同核销撤销请求");
        }
    }

    private RedemptionReversalReceipt reverseNew(long redemptionId, long orderId,
            long voucherId, long shopId, RedemptionReversalCommand request) {
        FinanceRedemptionRepository.LedgerEntry recognized = redemptions.lockRecognized(redemptionId);
        FinanceRedemptionRepository.LedgerEntry fee = redemptions.lockServiceFee(redemptionId);
        if (recognized == null || fee == null
                || recognized.shopId() != shopId || recognized.orderId() != orderId
                || recognized.voucherId() != voucherId || fee.shopId() != shopId
                || fee.orderId() != orderId || fee.voucherId() != voucherId) {
            throw FinanceBusinessException.conflict("REDEMPTION_LEDGER_FACT_MISSING",
                    "核销原始账本不完整");
        }
        if (redemptions.hasBlockingRefund(voucherId)) {
            throw FinanceBusinessException.conflict("REDEMPTION_REFUND_CONFLICT",
                    "核销关联券正在退款或已退款，不能撤销");
        }
        if (redemptions.isSettled(redemptionId)) {
            throw FinanceBusinessException.conflict("REDEMPTION_ALREADY_SETTLED",
                    "核销已进入结算，不能撤销");
        }
        var occurredAt = request.occurredAt().truncatedTo(ChronoUnit.SECONDS);
        if (redemptions.insertReversedIncome(identifiers.nextId(this).longValue(), recognized,
                redemptionId, occurredAt) != 1
                || redemptions.insertReversedServiceFee(identifiers.nextId(this).longValue(), fee,
                redemptionId, occurredAt) != 1) {
            throw new IllegalStateException("Redemption reversal ledger insert returned no row");
        }
        return new RedemptionReversalReceipt(Long.toString(redemptionId),
                -Math.abs(recognized.amount()), Math.abs(fee.amount()), occurredAt);
    }

    private RedemptionRecognitionReceipt recognizeNew(long redemptionId, long orderId,
            long voucherId, long shopId, RedemptionRecognitionCommand request) {
        int total = request.totalUseCount();
        int index = request.useIndex();
        long sale = splitPart(request.saleAmount(), total, index);
        long subsidy = splitPart(request.merchantSubsidyAmount(), total, index);
        long discount = splitPart(request.platformDiscountAmount(), total, index);
        long paid = splitPart(request.customerPaidAmount(), total, index);
        long feeBase = Math.max(0L, sale - subsidy);
        Integer configured = redemptions.findShopRate(shopId, request.occurredAt());
        if (configured == null) configured = redemptions.findDefaultRate(request.occurredAt());
        int rate = configured == null ? DEFAULT_SERVICE_FEE_RATE_BPS : configured;
        long voucherFeeBase = Math.max(0L, request.saleAmount() - request.merchantSubsidyAmount());
        long fee = splitPart(voucherFeeBase * rate / 10_000, total, index);
        long income = paid + discount - fee;
        var occurredAt = request.occurredAt().truncatedTo(ChronoUnit.SECONDS);
        if (redemptions.insertRecognized(identifiers.nextId(this).longValue(), shopId, orderId,
                voucherId, redemptionId, paid + discount, rate, feeBase, occurredAt) != 1
                || redemptions.insertServiceFee(identifiers.nextId(this).longValue(), shopId,
                orderId, voucherId, redemptionId, fee, rate, feeBase, occurredAt) != 1) {
            throw new IllegalStateException("Redemption ledger insert returned no row");
        }
        return new RedemptionRecognitionReceipt(Long.toString(redemptionId), sale, subsidy,
                discount, paid, feeBase, rate, fee, income, occurredAt);
    }

    private long splitPart(long amount, int parts, int index) {
        long base = amount / parts;
        return index == parts ? base + amount % parts : base;
    }

    private void requireGlobalTransaction() {
        if (RootContext.getXID() == null) {
            throw FinanceBusinessException.conflict("REDEMPTION_GLOBAL_TRANSACTION_REQUIRED",
                    "核销资金必须在全局事务中提交");
        }
    }

    private long identifier(String value, String field) {
        try {
            long parsed = Long.parseLong(value);
            if (parsed < 1) throw new NumberFormatException();
            return parsed;
        } catch (NumberFormatException exception) {
            throw new FinanceBusinessException(400, "INVALID_" + field.toUpperCase(), field + "无效");
        }
    }

    private String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
