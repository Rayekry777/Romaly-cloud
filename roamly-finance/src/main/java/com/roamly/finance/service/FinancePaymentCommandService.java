package com.roamly.finance.service;

import com.roamly.finance.exception.FinanceBusinessException;
import com.roamly.finance.repository.FinancePaymentRepository;

import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import com.roamly.api.finance.PaymentCaptureCommand;
import com.roamly.api.finance.PaymentCaptureReceipt;
import com.roamly.api.finance.PaymentResolutionReceipt;
import com.roamly.infrastructure.event.JdbcCommandDeduplication;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import org.apache.seata.core.context.RootContext;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;

/** 幂等保存支付结果，并在成功时追加不可变冻结账本。 */
@Service
public class FinancePaymentCommandService {
    private static final String COMMAND_TYPE = "PAYMENT_CAPTURE";
    private final FinancePaymentRepository payments;
    private final JdbcCommandDeduplication commands;
    private final IdentifierGenerator identifiers;
    private final JsonMapper json;

    /** 组装支付事实仓储、命令幂等和全局ID生成器。 */
    @Autowired
    public FinancePaymentCommandService(FinancePaymentRepository payments, JdbcTemplate jdbc,
            PlatformTransactionManager transactions, IdentifierGenerator identifiers,
            JsonMapper json) {
        this(payments, new JdbcCommandDeduplication(jdbc, transactions), identifiers, json);
    }

    FinancePaymentCommandService(FinancePaymentRepository payments,
            JdbcCommandDeduplication commands, IdentifierGenerator identifiers, JsonMapper json) {
        this.payments = payments;
        this.commands = commands;
        this.identifiers = identifiers;
        this.json = json;
    }

    /** 幂等保存支付事实；成功支付必须已加入调用方发起的Seata全局事务。 */
    public PaymentCaptureReceipt capture(String caller, String idempotencyKey,
            PaymentCaptureCommand request) {
        long orderId = identifier(request.orderId(), "orderId");
        long userId = identifier(request.userId(), "userId");
        long shopId = identifier(request.shopId(), "shopId");
        var occurredAt = request.occurredAt().truncatedTo(ChronoUnit.SECONDS);
        // 单体以“订单 + 幂等键”复用首次支付事实；重放时改变Mock场景或客户端时间
        // 不能把首次失败改写为成功，也不能误报为另一笔支付请求。
        String fingerprint = sha256(String.join("|", request.orderId(), request.userId(),
                request.shopId(), request.amount().toString(), request.provider()));
        try {
            var result = commands.execute(caller, COMMAND_TYPE, idempotencyKey, fingerprint,
                    () -> json.valueToTree(captureNew(orderId, userId, shopId,
                            idempotencyKey, request, occurredAt)));
            return json.treeToValue(result, PaymentCaptureReceipt.class);
        } catch (JdbcCommandDeduplication.FingerprintConflict exception) {
            throw FinanceBusinessException.conflict("PAYMENT_IDEMPOTENCY_CONFLICT",
                    "幂等键已用于不同支付请求");
        }
    }

    /** 只读解析当前幂等键或订单既有完成支付，不创建支付或账本事实。 */
    public PaymentResolutionReceipt resolve(String orderIdValue, String idempotencyKey) {
        long orderId = identifier(orderIdValue, "orderId");
        var fact = payments.findResolution(orderId, idempotencyKey);
        if (fact == null) return new PaymentResolutionReceipt(false, null);
        var receipt = new PaymentCaptureReceipt(Long.toString(fact.id()), Long.toString(fact.orderId()),
                fact.provider(), fact.status(), fact.amount(), fact.failureReason(), fact.occurredAt());
        return new PaymentResolutionReceipt(true, receipt);
    }

    private PaymentCaptureReceipt captureNew(long orderId, long userId, long shopId,
            String idempotencyKey, PaymentCaptureCommand request,
            java.time.LocalDateTime occurredAt) {
        var keyed = payments.findByOrderAndKey(orderId, idempotencyKey);
        if (keyed != null) return compatible(keyed, userId, shopId, request);
        var completed = payments.findCompletedForUpdate(orderId);
        if (completed != null) return compatible(completed, userId, shopId, request);

        boolean succeeded = "MOCK_SUCCESS".equals(request.scenario());
        if (succeeded && RootContext.getXID() == null) {
            throw FinanceBusinessException.conflict("PAYMENT_GLOBAL_TRANSACTION_REQUIRED",
                    "支付成功必须在全局事务中提交");
        }
        long transactionId = identifiers.nextId(this).longValue();
        String status = succeeded ? "SUCCEEDED" : "FAILED";
        String failureReason = succeeded ? null : "模拟支付失败";
        try {
            if (payments.insertPayment(transactionId, orderId, userId, idempotencyKey,
                    request.provider(), status, request.amount(), failureReason, occurredAt) != 1) {
                throw new IllegalStateException("Payment transaction insert returned no row");
            }
            if (succeeded) {
                long ledgerId = identifiers.nextId("payment-frozen-ledger").longValue();
                if (payments.insertFrozenLedger(ledgerId, shopId, orderId,
                        request.amount(), occurredAt) != 1) {
                    throw new IllegalStateException("Payment ledger insert returned no row");
                }
            }
        } catch (DuplicateKeyException exception) {
            var winner = payments.findCompletedForUpdate(orderId);
            if (winner != null) return compatible(winner, userId, shopId, request);
            throw FinanceBusinessException.conflict("PAYMENT_IDEMPOTENCY_CONFLICT",
                    "支付请求正在处理中，请稍后重试");
        }
        return new PaymentCaptureReceipt(Long.toString(transactionId), Long.toString(orderId),
                request.provider(), status, request.amount(), failureReason, occurredAt);
    }

    private PaymentCaptureReceipt compatible(FinancePaymentRepository.PaymentFact fact,
            long userId, long shopId, PaymentCaptureCommand request) {
        if (fact.userId() != userId || fact.amount() != request.amount()
                || !fact.provider().equals(request.provider())
                || isCompleted(fact.status()) && !java.util.Objects.equals(fact.shopId(), shopId)) {
            throw FinanceBusinessException.conflict("PAYMENT_FACT_CONFLICT",
                    "订单已有不一致的支付事实");
        }
        return new PaymentCaptureReceipt(Long.toString(fact.id()), Long.toString(fact.orderId()),
                fact.provider(), fact.status(), fact.amount(), fact.failureReason(), fact.occurredAt());
    }

    private boolean isCompleted(String status) {
        return "SUCCEEDED".equals(status) || "PARTIALLY_REFUNDED".equals(status)
                || "REFUNDED".equals(status);
    }

    private long identifier(String value, String field) {
        try {
            long result = Long.parseLong(value);
            if (result <= 0) throw new NumberFormatException();
            return result;
        } catch (NumberFormatException exception) {
            throw new FinanceBusinessException(400, "INVALID_ID", field + "必须是正整数字符串");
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
