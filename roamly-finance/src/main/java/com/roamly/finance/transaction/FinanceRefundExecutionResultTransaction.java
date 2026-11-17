package com.roamly.finance.transaction;

import com.roamly.finance.channel.FinanceRefundGatewayResult;
import com.roamly.finance.client.FinanceRefundTradeGateway;
import com.roamly.finance.event.FinanceRefundEventStore;
import com.roamly.finance.exception.FinanceBusinessException;
import com.roamly.finance.repository.FinanceRefundRepository;

import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import com.roamly.api.trade.RefundExecutionResultCommand;
import com.roamly.api.trade.RefundExecutionResultReceipt;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.HexFormat;
import org.apache.seata.core.context.RootContext;
import org.apache.seata.spring.annotation.GlobalTransactional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 在独立全局事务中校验租约并原子提交finance与trade退款终态。 */
@Component
public class FinanceRefundExecutionResultTransaction {
    private final FinanceRefundRepository refunds;
    private final FinanceRefundTradeGateway trade;
    private final FinanceRefundEventStore events;
    private final IdentifierGenerator identifiers;
    private final Clock clock;
    private final int maxAttempts;

    /** 创建结果事务并限制最小重试次数为一次。 */
    public FinanceRefundExecutionResultTransaction(FinanceRefundRepository refunds,
            FinanceRefundTradeGateway trade, FinanceRefundEventStore events,
            IdentifierGenerator identifiers, Clock clock,
            @Value("${ray.refund.max-attempts:3}") int maxAttempts) {
        this.refunds = refunds; this.trade = trade; this.events = events;
        this.identifiers = identifiers; this.clock = clock;
        this.maxAttempts = Math.max(1, maxAttempts);
    }

    /** 仅当前未过期租约持有者可提交；返回未应用表示消息可安全确认。 */
    @Transactional
    @GlobalTransactional(name = "roamly-refund-execution-result", timeoutMills = 10_000,
            rollbackFor = Exception.class)
    public Outcome apply(long attemptId, String workerId, FinanceRefundGatewayResult result) {
        requireGlobalTransaction();
        LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
        FinanceRefundRepository.ExecutionAttempt attempt =
                refunds.lockExecutionAttempt(attemptId);
        if (attempt == null || !"PROCESSING".equals(attempt.status())
                || !Objects.equals(workerId, attempt.leaseOwner())
                || !attempt.leaseActive()) {
            return new Outcome(false, RootContext.getXID());
        }
        FinanceRefundRepository.Refund refund = refunds.lockRefund(attempt.refundId());
        if (refund == null) {
            throw new IllegalStateException("退款任务缺少申请主记录: " + attempt.refundId());
        }
        List<FinanceRefundRepository.Item> items = refunds.findItems(refund.id());
        if (items.isEmpty()) {
            throw new IllegalStateException("退款申请缺少逐券明细: " + refund.id());
        }
        String status;
        String executionStatus;
        switch (result.status()) {
            case SUCCESS -> {
                RefundExecutionResultReceipt receipt = applyTrade(refund, attempt, items,
                        "SUCCEEDED", now);
                complete(refund, attempt, items, result, receipt, now);
                status = "SUCCEEDED"; executionStatus = "SUCCESS";
            }
            case PENDING, RETRYABLE_FAILURE -> {
                boolean exhausted = result.status()
                        == FinanceRefundGatewayResult.Status.RETRYABLE_FAILURE
                        && attempt.retryCount() >= maxAttempts;
                if (exhausted) {
                    applyTrade(refund, attempt, items, "MANUAL_REQUIRED", now);
                    requireManual(refund, attempt, result, now);
                    status = "FAILED"; executionStatus = "MANUAL_REQUIRED";
                } else {
                    postpone(refund, attempt, result, now);
                    status = "PROCESSING"; executionStatus = "RETRY_WAITING";
                }
            }
            default -> throw new IllegalStateException("Unsupported refund result");
        }
        String xid = RootContext.getXID();
        events.appendExecutionResult(refund, status, executionStatus, result.failureCode(),
                UUID.randomUUID().toString().replace("-", ""), xid, now);
        return new Outcome(true, xid);
    }

    private RefundExecutionResultReceipt applyTrade(FinanceRefundRepository.Refund refund,
            FinanceRefundRepository.ExecutionAttempt attempt,
            List<FinanceRefundRepository.Item> items, String result, LocalDateTime now) {
        var command = new RefundExecutionResultCommand(Long.toString(refund.id()),
                Long.toString(refund.orderId()), result,
                items.stream().map(item -> Long.toString(item.voucherId())).toList(), now);
        RefundExecutionResultReceipt receipt = trade.apply(
                derivedKey(attempt.idempotencyKey(), refund.version(), result), command);
        boolean valid = receipt != null && receipt.refundId().equals(command.refundId())
                && receipt.orderId().equals(command.orderId()) && receipt.result().equals(result)
                && ("SUCCEEDED".equals(result)
                    ? ("REFUNDED".equals(receipt.orderAfterSaleStatus())
                        && receipt.fullyRefunded())
                        || ("PARTIALLY_REFUNDED".equals(receipt.orderAfterSaleStatus())
                            && !receipt.fullyRefunded())
                    : "REFUND_FAILED".equals(receipt.orderAfterSaleStatus())
                        && !receipt.fullyRefunded());
        if (!valid) {
            throw new FinanceBusinessException(503, "TRADE_AUTHORITY_INVALID_RESPONSE",
                    "交易服务退款结果回执无效");
        }
        return receipt;
    }

    private void complete(FinanceRefundRepository.Refund refund,
            FinanceRefundRepository.ExecutionAttempt attempt,
            List<FinanceRefundRepository.Item> items, FinanceRefundGatewayResult result,
            RefundExecutionResultReceipt receipt, LocalDateTime now) {
        FinanceRefundRepository.Payment payment = refunds.findPayment(refund.orderId());
        if (payment == null) throw new IllegalStateException("退款订单缺少支付事实: " + refund.id());
        requireOne(refunds.completeAttempt(attempt.id(), result.providerRefundNo(), now));
        requireOne(refunds.completeRefund(refund.id(), result.providerRefundNo(),
                payment.provider(), now));
        if (refunds.completeItems(refund.id(), now) != items.size()) {
            throw new IllegalStateException("退款逐券完成数量不一致: " + refund.id());
        }
        requireOne(refunds.updatePaymentRefundStatus(
                refund.orderId(), receipt.fullyRefunded(), now));
        insertLedger(refund, items, now);
    }

    private void insertLedger(FinanceRefundRepository.Refund refund,
            List<FinanceRefundRepository.Item> items, LocalDateTime now) {
        refunds.insertRefundLedger(identifiers.nextId(this).longValue(), refund.shopId(),
                refund.orderId(), null, "REFUND-" + refund.id(), "REFUND_REVERSED", "DEBIT",
                -refund.amount(), now);
        for (FinanceRefundRepository.Item item : items) {
            String event = "REFUND-ITEM-" + refund.id() + "-" + item.id();
            if (item.reversedIncomeAmount() != 0) {
                refunds.insertRefundLedger(identifiers.nextId(this).longValue(), refund.shopId(),
                        refund.orderId(), item.voucherId(), event, "REFUND_REVENUE_REVERSED",
                        "DEBIT", -Math.abs(item.reversedIncomeAmount()), now);
            }
            if (item.refundedServiceFeeAmount() > 0) {
                refunds.insertRefundLedger(identifiers.nextId(this).longValue(), refund.shopId(),
                        refund.orderId(), item.voucherId(), event, "SERVICE_FEE_REFUNDED",
                        "CREDIT", item.refundedServiceFeeAmount(), now);
            }
        }
    }

    private void postpone(FinanceRefundRepository.Refund refund,
            FinanceRefundRepository.ExecutionAttempt attempt,
            FinanceRefundGatewayResult result, LocalDateTime now) {
        requireOne(refunds.postponeAttempt(attempt.id(), result.providerRefundNo(),
                result.failureCode(), bounded(result.failureMessage()), now.plusSeconds(10)));
        requireOne(refunds.postponeRefund(refund.id(), result.failureCode(),
                bounded(result.failureMessage()), attempt.retryCount(),
                result.status() == FinanceRefundGatewayResult.Status.RETRYABLE_FAILURE, now));
    }

    private void requireManual(FinanceRefundRepository.Refund refund,
            FinanceRefundRepository.ExecutionAttempt attempt,
            FinanceRefundGatewayResult result, LocalDateTime now) {
        requireOne(refunds.requireManualAttempt(attempt.id(), result.providerRefundNo(),
                result.failureCode(), bounded(result.failureMessage()), now));
        requireOne(refunds.requireManualRefund(refund.id(), result.failureCode(),
                bounded(result.failureMessage()), attempt.retryCount(), now));
        refunds.failProcessingItems(refund.id(), now);
    }

    private String bounded(String value) {
        return value == null || value.length() <= 500 ? value : value.substring(0, 500);
    }

    private String derivedKey(String key, int refundVersion, String result) {
        // 渠道键始终复用；履约结果命令按聚合版本区分人工重试前后的不同事实。
        String suffix = ":result:" + refundVersion + ":" + result;
        return key.length() + suffix.length() <= 128 ? key + suffix
                : "sha256:" + sha256(key + suffix);
    }

    private String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private void requireGlobalTransaction() {
        if (RootContext.getXID() == null) {
            throw new FinanceBusinessException(503, "REFUND_GLOBAL_TRANSACTION_REQUIRED",
                    "退款结果必须在全局事务中提交");
        }
    }

    private void requireOne(int updated) {
        if (updated != 1) {
            throw FinanceBusinessException.conflict("REFUND_EXECUTION_STATE_CONFLICT",
                    "退款执行状态已变化");
        }
    }

    /** 结果事务是否由当前租约实际应用及其全局事务标识。 */
    public record Outcome(boolean applied, String xid) {}
}
