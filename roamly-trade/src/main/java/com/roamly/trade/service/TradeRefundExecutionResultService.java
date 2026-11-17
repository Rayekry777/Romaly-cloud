package com.roamly.trade.service;

import com.roamly.trade.repository.TradeRefundRepository;

import com.roamly.trade.exception.BusinessException;
import com.roamly.api.trade.RefundExecutionResultCommand;
import com.roamly.api.trade.RefundExecutionResultReceipt;
import com.roamly.infrastructure.event.JdbcCommandDeduplication;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.HexFormat;
import org.apache.seata.core.context.RootContext;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 在finance结果全局事务中推进trade自有券与订单售后终态。 */
@Service
public class TradeRefundExecutionResultService {
    private static final String COMMAND = "REFUND_EXECUTION_RESULT";
    private final TradeRefundRepository refunds;
    private final JdbcCommandDeduplication commands;
    private final JsonMapper json;

    /** 创建只写trade自有事实的退款结果服务。 */
    @Autowired
    public TradeRefundExecutionResultService(TradeRefundRepository refunds, JdbcTemplate jdbc,
            PlatformTransactionManager transactions, JsonMapper json) {
        this(refunds, new JdbcCommandDeduplication(jdbc, transactions), json);
    }

    TradeRefundExecutionResultService(TradeRefundRepository refunds,
            JdbcCommandDeduplication commands, JsonMapper json) {
        this.refunds = refunds;
        this.commands = commands;
        this.json = json;
    }

    /** 应用成功或人工处理终态；相同业务键只能重放相同结果。 */
    public RefundExecutionResultReceipt apply(String caller, String idempotencyKey,
            RefundExecutionResultCommand request) {
        requireGlobalTransaction();
        long refundId = identifier(request.refundId(), "refundId");
        long orderId = identifier(request.orderId(), "orderId");
        if (!java.util.Set.of("SUCCEEDED", "MANUAL_REQUIRED").contains(request.result())) {
            throw BusinessException.badRequest("INVALID_REFUND_RESULT", "退款执行结果无效");
        }
        var voucherIds = request.voucherIds().stream()
                .map(value -> identifier(value, "voucherId")).sorted().toList();
        if (voucherIds.stream().distinct().count() != voucherIds.size()) {
            throw BusinessException.badRequest("DUPLICATE_VOUCHER_ID", "退款券不能重复");
        }
        // 完成时间是首次落库时间，不属于渠道结果的业务身份；恢复重放可携带新的观察时间。
        String fingerprint = sha256(refundId + "|" + orderId + "|" + request.result()
                + "|" + voucherIds);
        try {
            JsonNode result = commands.execute(caller, COMMAND, idempotencyKey, fingerprint,
                    () -> json.valueToTree(applyNew(refundId, orderId, voucherIds, request)));
            return json.treeToValue(result, RefundExecutionResultReceipt.class);
        } catch (JdbcCommandDeduplication.FingerprintConflict exception) {
            throw BusinessException.conflict("REFUND_RESULT_IDEMPOTENCY_CONFLICT",
                    "幂等键已用于不同退款执行结果");
        }
    }

    private RefundExecutionResultReceipt applyNew(long refundId, long orderId,
            java.util.List<Long> voucherIds, RefundExecutionResultCommand request) {
        TradeRefundRepository.Order order = refunds.lockOrder(orderId);
        if (order == null) throw BusinessException.notFound("ORDER_NOT_FOUND", "订单不存在");
        if (!"PAID".equals(order.status())) {
            throw BusinessException.conflict("REFUND_ORDER_NOT_ELIGIBLE", "订单当前不可退款");
        }
        for (long voucherId : voucherIds) {
            TradeRefundRepository.Voucher voucher = refunds.lockVoucher(voucherId);
            if (voucher == null || voucher.orderId() != orderId
                    || voucher.shopId() != order.shopId()
                    || !"REFUNDING".equals(voucher.status())) {
                throw BusinessException.conflict(
                        "VOUCHER_REFUND_STATE_CONFLICT", "退款券状态已变化");
            }
        }
        var now = request.completedAt().truncatedTo(ChronoUnit.SECONDS);
        String orderStatus;
        boolean fullyRefunded = false;
        if ("SUCCEEDED".equals(request.result())) {
            for (long voucherId : voucherIds) {
                if (refunds.markRefunded(voucherId, now) != 1) {
                    throw BusinessException.conflict(
                            "VOUCHER_REFUND_STATE_CONFLICT", "退款券状态已变化");
                }
            }
            TradeRefundRepository.OrderRefundSummary summary =
                    refunds.refreshOrderAfterSuccess(orderId, now);
            orderStatus = summary.status();
            fullyRefunded = summary.fullyRefunded();
        } else {
            if (refunds.markOrderRefundFailed(orderId, now) != 1) {
                throw BusinessException.conflict(
                        "REFUND_ORDER_NOT_ELIGIBLE", "订单当前不可退款");
            }
            orderStatus = "REFUND_FAILED";
        }
        return new RefundExecutionResultReceipt(Long.toString(refundId), Long.toString(orderId),
                request.result(), orderStatus, fullyRefunded);
    }

    private void requireGlobalTransaction() {
        if (RootContext.getXID() == null) {
            throw BusinessException.conflict("REFUND_GLOBAL_TRANSACTION_REQUIRED",
                    "退款结果必须在全局事务中提交");
        }
    }

    private long identifier(String value, String field) {
        try {
            long parsed = Long.parseLong(value);
            if (parsed < 1) throw new NumberFormatException();
            return parsed;
        } catch (RuntimeException exception) {
            throw BusinessException.badRequest("INVALID_" + field.toUpperCase(), field + "无效");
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
