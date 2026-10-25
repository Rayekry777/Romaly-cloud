package com.roamly.finance;

import com.ray.dto.ConsumerRefundDTO;
import com.ray.dto.VoucherRefundDTO;
import com.ray.vo.VoucherRefundItemVO;
import com.ray.vo.VoucherRefundVO;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/** 消费者退款公开编排；identity在全局事务外校验，业务写入在短事务内完成。 */
@Service
public class FinanceRefundService {
    private final FinanceAuthorityGateway authorities;
    private final FinanceRefundTransaction transaction;
    private final FinanceRefundRepository refunds;
    private final FinanceRefundEventStore events;

    public FinanceRefundService(FinanceAuthorityGateway authorities,
            FinanceRefundTransaction transaction, FinanceRefundRepository refunds,
            FinanceRefundEventStore events) {
        this.authorities = authorities; this.transaction = transaction;
        this.refunds = refunds; this.events = events;
    }

    public VoucherRefundVO requestSingle(long voucherId, VoucherRefundDTO request,
            String idempotencyKey) {
        if (request.quantity() == null || request.quantity() != 1) {
            throw FinanceBusinessException.badRequest("REFUND_QUANTITY_INVALID",
                    "单券退款数量只能为 1");
        }
        return create(null, List.of(voucherId), request.reasonCode(), request.description(),
                idempotencyKey, "SINGLE");
    }

    public VoucherRefundVO requestOrder(ConsumerRefundDTO request, String idempotencyKey) {
        return create(request.orderId(), request.voucherIds(), request.reasonCode(),
                request.description(), idempotencyKey, "ORDER");
    }

    private VoucherRefundVO create(Long orderId, List<Long> voucherIds, String reason,
            String description, String idempotencyKey, String mode) {
        long userId = positive(authorities.requireConsumer().id());
        List<Long> normalized = voucherIds.stream().distinct().sorted().toList();
        String fingerprint = sha256(mode + "|" + userId + "|"
                + (orderId == null ? "" : orderId) + "|"
                + normalized.stream().map(String::valueOf)
                        .reduce((a, b) -> a + "," + b).orElse("")
                + "|" + reason + "|" + (description == null ? "" : description));
        var outcome = transaction.create(userId, orderId, normalized, reason, description,
                idempotencyKey, fingerprint, authorities.requestId());
        events.markGlobalCommitted(outcome.xid());
        FinanceRefundRepository.Refund refund = refunds.findRefund(outcome.refundId());
        if (refund == null || refund.userId() != userId) {
            throw new FinanceBusinessException(500, "REFUND_FACT_MISSING", "退款记录不存在");
        }
        return toView(refund);
    }

    private VoucherRefundVO toView(FinanceRefundRepository.Refund refund) {
        List<VoucherRefundItemVO> items = refunds.findItems(refund.id()).stream()
                .map(item -> new VoucherRefundItemVO(Long.toString(item.id()),
                        Long.toString(item.voucherId()), item.redeemed(), item.saleAmount(),
                        item.customerPaidAmount(), item.platformSubsidyAmount(),
                        item.merchantSubsidyAmount(), item.serviceFeeAmount(),
                        item.refundableAmount(), item.refundAmount(), item.status(),
                        item.reversedIncomeAmount(), item.refundedServiceFeeAmount()))
                .toList();
        return new VoucherRefundVO(Long.toString(refund.id()),
                Long.toString(refund.voucherId()), Long.toString(refund.orderId()), refund.amount(),
                refund.status(), refund.reason(), reasonLabel(refund.reason()), refund.description(),
                refund.productTitle(), refund.paymentProvider(), Long.toString(refund.id()),
                Long.toString(refund.orderId()), refund.requestedTime(), refund.processedTime(),
                refund.source(), refund.rejectReason(), refund.failureCode(), refund.failureMessage(),
                refund.providerRefundNo(), refund.decisionStatus(), refund.executionStatus(),
                nullable(refund.ticketId()), refund.executionStartedTime(), refund.lastFailureTime(),
                refund.retryCount(), nullable(refund.currentHandlerId()),
                nullable(refund.reviewerAdminId()), refund.reviewNote(), refund.version(), items);
    }

    private long positive(String value) {
        try {
            long parsed = Long.parseLong(value);
            if (parsed < 1) throw new NumberFormatException();
            return parsed;
        } catch (RuntimeException exception) {
            throw new FinanceBusinessException(503, "CONSUMER_AUTH_SERVICE_UNAVAILABLE",
                    "消费者认证服务暂不可用");
        }
    }

    private String nullable(Long value) { return value == null ? null : value.toString(); }

    private String reasonLabel(String code) {
        if (code == null || code.isBlank()) return code;
        return Map.ofEntries(Map.entry("PLAN_CHANGED", "计划有变没时间消费"),
                Map.entry("BOUGHT_WRONG", "买多了/买错了"),
                Map.entry("SAFETY_CONCERN", "担心安全问题"),
                Map.entry("REGRET", "后悔了，不想要了"),
                Map.entry("MISTOOK_DELIVERY", "误以为是外卖"),
                Map.entry("RULES_UNCLEAR", "没看清使用规则"),
                Map.entry("QUEUE_TOO_LONG", "预约不上/排队太久"),
                Map.entry("CANNOT_CONTACT_SHOP", "联系不上商家"),
                Map.entry("SHOP_NOT_SERVING", "商家营业但不接待"),
                Map.entry("OTHER", "其他")).getOrDefault(code, code);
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
