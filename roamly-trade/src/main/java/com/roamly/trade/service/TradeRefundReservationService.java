package com.roamly.trade.service;

import com.roamly.trade.repository.TradeRefundRepository;

import com.roamly.trade.exception.BusinessException;
import com.roamly.api.trade.RefundReservationCommand;
import com.roamly.api.trade.RefundReservationReceipt;
import com.roamly.api.trade.RefundVoucherSnapshot;
import com.roamly.infrastructure.event.JdbcCommandDeduplication;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import org.apache.seata.core.context.RootContext;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;

/** 在finance发起的短全局事务中校验消费者资格并预占退款券。 */
@Service
public class TradeRefundReservationService {
    private static final String COMMAND = "CONSUMER_REFUND_RESERVE";
    private final TradeRefundRepository refunds;
    private final JdbcCommandDeduplication commands;
    private final JsonMapper json;

    @Autowired
    public TradeRefundReservationService(TradeRefundRepository refunds, JdbcTemplate jdbc,
            PlatformTransactionManager transactions, JsonMapper json) {
        this(refunds, new JdbcCommandDeduplication(jdbc, transactions), json);
    }

    TradeRefundReservationService(TradeRefundRepository refunds,
            JdbcCommandDeduplication commands, JsonMapper json) {
        this.refunds = refunds; this.commands = commands; this.json = json;
    }

    /** 同键同一组券返回首次回执；同键换订单、用户或券集合稳定冲突。 */
    public RefundReservationReceipt reserve(String caller, String idempotencyKey,
            RefundReservationCommand request) {
        requireGlobalTransaction();
        long refundId = identifier(request.refundId(), "refundId");
        long userId = identifier(request.userId(), "userId");
        List<Long> voucherIds = request.voucherIds().stream()
                .map(value -> identifier(value, "voucherId")).distinct().sorted().toList();
        long orderId;
        if (request.orderId() == null) {
            if (voucherIds.size() != 1) {
                throw BusinessException.badRequest("REFUND_ORDER_REQUIRED", "多券退款必须指定订单");
            }
            Long resolved = refunds.findOwnedVoucherOrder(voucherIds.getFirst(), userId);
            if (resolved == null) {
                throw BusinessException.notFound("USER_VOUCHER_NOT_FOUND", "用户券不存在");
            }
            orderId = resolved;
        } else {
            orderId = identifier(request.orderId(), "orderId");
        }
        String fingerprint = sha256(refundId + "|" + userId + "|" + orderId + "|"
                + voucherIds.stream().map(String::valueOf).reduce((a, b) -> a + "," + b).orElse(""));
        try {
            var result = commands.execute(caller, COMMAND, idempotencyKey, fingerprint,
                    () -> json.valueToTree(reserveNew(refundId, userId, orderId,
                            voucherIds, request)));
            return json.treeToValue(result, RefundReservationReceipt.class);
        } catch (JdbcCommandDeduplication.FingerprintConflict exception) {
            throw BusinessException.conflict("REFUND_RESERVATION_IDEMPOTENCY_CONFLICT",
                    "幂等键已用于不同退款预占请求");
        }
    }

    private RefundReservationReceipt reserveNew(long refundId, long userId, long orderId,
            List<Long> voucherIds, RefundReservationCommand request) {
        TradeRefundRepository.Order order = refunds.lockOrder(orderId);
        if (order == null || order.userId() != userId) {
            throw BusinessException.notFound("ORDER_NOT_FOUND", "订单不存在");
        }
        if (!"PAID".equals(order.status())) {
            throw BusinessException.conflict("REFUND_ORDER_NOT_ELIGIBLE", "订单当前不可退款");
        }
        var snapshots = new ArrayList<RefundVoucherSnapshot>();
        long amount = 0L;
        for (long voucherId : voucherIds) {
            TradeRefundRepository.Voucher voucher = refunds.lockVoucher(voucherId);
            if (voucher == null || voucher.userId() != userId || voucher.orderId() != orderId
                    || voucher.shopId() != order.shopId()) {
                throw BusinessException.conflict("VOUCHER_REFUND_NOT_ALLOWED", "存在不可退款的券");
            }
            if (!"UNUSED".equals(voucher.status())) {
                throw BusinessException.conflict("VOUCHER_REFUND_NOT_ALLOWED", "券当前状态不可退款");
            }
            boolean expired = voucher.expireTime() != null
                    && !voucher.expireTime().isAfter(request.requestedAt());
            boolean allowed = expired ? voucher.refundExpired() : voucher.refundAnytime();
            if (!allowed) {
                throw BusinessException.conflict("VOUCHER_REFUND_NOT_ALLOWED", "商品规则不支持退款");
            }
            amount = Math.addExact(amount, voucher.customerPaidAmount());
            snapshots.add(new RefundVoucherSnapshot(Long.toString(voucher.id()),
                    voucher.sequenceNo(), false, voucher.saleAmount(),
                    voucher.customerPaidAmount(), voucher.platformDiscountAmount(),
                    voucher.merchantSubsidyAmount(), 0L, voucher.customerPaidAmount(),
                    0L, 0L));
        }
        var now = request.requestedAt().truncatedTo(ChronoUnit.SECONDS);
        for (long voucherId : voucherIds) {
            if (refunds.markRefunding(voucherId, now) != 1) {
                throw BusinessException.conflict("VOUCHER_REFUND_STATE_CONFLICT", "用户券状态已变化");
            }
        }
        if (refunds.markOrderRefunding(orderId, now) != 1) {
            throw BusinessException.conflict("REFUND_ORDER_NOT_ELIGIBLE", "订单当前不可退款");
        }
        return new RefundReservationReceipt(Long.toString(refundId), Long.toString(orderId),
                Long.toString(userId), Long.toString(order.shopId()), order.productTitle(), amount,
                "AUTO_APPROVED", List.copyOf(snapshots));
    }

    private void requireGlobalTransaction() {
        if (RootContext.getXID() == null) {
            throw BusinessException.conflict("REFUND_GLOBAL_TRANSACTION_REQUIRED",
                    "退款券预占必须在全局事务中提交");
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
