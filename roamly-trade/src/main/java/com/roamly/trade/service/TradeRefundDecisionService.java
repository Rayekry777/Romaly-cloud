package com.roamly.trade.service;

import com.roamly.trade.repository.TradeRefundRepository;

import com.roamly.trade.exception.BusinessException;
import com.roamly.api.trade.RefundDecisionCommand;
import com.roamly.api.trade.RefundDecisionReceipt;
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
import tools.jackson.databind.json.JsonMapper;

/** 在finance全局事务中确认审批，或按退款明细快照释放驳回券。 */
@Service
public class TradeRefundDecisionService {
    private static final String COMMAND = "REFUND_REVIEW_DECISION";
    private final TradeRefundRepository refunds;
    private final JdbcCommandDeduplication commands;
    private final JsonMapper json;

    @Autowired
    public TradeRefundDecisionService(TradeRefundRepository refunds, JdbcTemplate jdbc,
            PlatformTransactionManager transactions, JsonMapper json) {
        this(refunds, new JdbcCommandDeduplication(jdbc, transactions), json);
    }

    TradeRefundDecisionService(TradeRefundRepository refunds,
            JdbcCommandDeduplication commands, JsonMapper json) {
        this.refunds = refunds; this.commands = commands; this.json = json;
    }

    public RefundDecisionReceipt decide(String caller, String idempotencyKey,
            RefundDecisionCommand request) {
        requireGlobalTransaction();
        long refundId = identifier(request.refundId(), "refundId");
        long orderId = identifier(request.orderId(), "orderId");
        var vouchers = request.vouchers().stream()
                .sorted(Comparator.comparingLong(v -> identifier(v.voucherId(), "voucherId")))
                .toList();
        if (vouchers.stream().map(v -> v.voucherId()).distinct().count() != vouchers.size()) {
            throw BusinessException.badRequest("DUPLICATE_VOUCHER_ID", "退款券不能重复");
        }
        String fingerprint = sha256(refundId + "|" + orderId + "|" + request.decision()
                + "|" + request.refreshOrderAfterSale() + "|" + vouchers);
        try {
            var result = commands.execute(caller, COMMAND, idempotencyKey, fingerprint,
                    () -> json.valueToTree(apply(refundId, orderId, vouchers, request)));
            return json.treeToValue(result, RefundDecisionReceipt.class);
        } catch (JdbcCommandDeduplication.FingerprintConflict exception) {
            throw BusinessException.conflict("REFUND_DECISION_IDEMPOTENCY_CONFLICT",
                    "幂等键已用于不同退款审核命令");
        }
    }

    private RefundDecisionReceipt apply(long refundId, long orderId,
            java.util.List<com.roamly.api.trade.RefundDecisionVoucher> vouchers,
            RefundDecisionCommand request) {
        TradeRefundRepository.Order order = refunds.lockOrder(orderId);
        if (order == null) throw BusinessException.notFound("ORDER_NOT_FOUND", "订单不存在");
        if (!"PAID".equals(order.status())) {
            throw BusinessException.conflict("REFUND_ORDER_NOT_ELIGIBLE", "订单当前不可退款");
        }
        for (var item : vouchers) {
            long voucherId = identifier(item.voucherId(), "voucherId");
            var voucher = refunds.lockVoucher(voucherId);
            if (voucher == null || voucher.orderId() != orderId
                    || voucher.shopId() != order.shopId()
                    || !"REFUNDING".equals(voucher.status())) {
                throw BusinessException.conflict(
                        "VOUCHER_REFUND_STATE_CONFLICT", "退款券状态已变化");
            }
        }
        var now = request.decidedAt().truncatedTo(ChronoUnit.SECONDS);
        String orderStatus;
        if ("APPROVED".equals(request.decision())) {
            if (refunds.confirmOrderRefunding(orderId, now) != 1) {
                throw BusinessException.conflict(
                        "REFUND_ORDER_NOT_ELIGIBLE", "订单当前不可退款");
            }
            orderStatus = "REFUNDING";
        } else {
            for (var item : vouchers) {
                if (refunds.restoreVoucher(identifier(item.voucherId(), "voucherId"),
                        item.redeemed(), now) != 1) {
                    throw BusinessException.conflict(
                            "VOUCHER_REFUND_STATE_CONFLICT", "退款券状态已变化");
                }
            }
            orderStatus = request.refreshOrderAfterSale()
                    ? refunds.refreshOrderAfterRejection(orderId, now)
                    : order.afterSaleStatus();
        }
        return new RefundDecisionReceipt(Long.toString(refundId), Long.toString(orderId),
                request.decision(), orderStatus);
    }

    private void requireGlobalTransaction() {
        if (RootContext.getXID() == null) {
            throw BusinessException.conflict("REFUND_GLOBAL_TRANSACTION_REQUIRED",
                    "退款审核必须在全局事务中提交");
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
