package com.roamly.trade.service;

import com.roamly.trade.repository.TradeManagedRefundRepository;
import com.roamly.trade.security.TradeAuthorityGateway;

import com.roamly.trade.exception.BusinessException;
import com.roamly.api.product.ProductOrderPresentation;
import com.roamly.api.trade.ManagedRefundReservationCommand;
import com.roamly.api.trade.RefundReservationReceipt;
import com.roamly.api.trade.RefundVoucherSnapshot;
import com.roamly.infrastructure.event.JdbcCommandDeduplication;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.apache.seata.core.context.RootContext;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 在finance短全局事务中预占商户或管理员来源退款券。 */
@Service
public class TradeManagedRefundReservationService {
    private static final String COMMAND = "MANAGED_REFUND_RESERVE";
    private final TradeManagedRefundRepository refunds;
    private final TradeAuthorityGateway authorities;
    private final JdbcCommandDeduplication commands;
    private final JsonMapper json;

    /** 创建带本地命令去重和当前商品规则校验的管理退款服务。 */
    @Autowired
    public TradeManagedRefundReservationService(TradeManagedRefundRepository refunds,
            TradeAuthorityGateway authorities, JdbcTemplate jdbc,
            PlatformTransactionManager transactions, JsonMapper json) {
        this(refunds, authorities, new JdbcCommandDeduplication(jdbc, transactions), json);
    }

    TradeManagedRefundReservationService(TradeManagedRefundRepository refunds,
            TradeAuthorityGateway authorities, JdbcCommandDeduplication commands,
            JsonMapper json) {
        this.refunds = refunds; this.authorities = authorities;
        this.commands = commands; this.json = json;
    }

    /** 同键同业务集合返回首次回执；输入顺序只用于首次主券和返回快照。 */
    public RefundReservationReceipt reserve(String caller, String idempotencyKey,
            ManagedRefundReservationCommand request) {
        requireGlobalTransaction();
        long refundId = identifier(request.refundId(), "refundId");
        long applicantId = identifier(request.applicantId(), "applicantId");
        long orderId = identifier(request.orderId(), "orderId");
        String source = source(request.source());
        Long requestedShopId = request.shopId() == null ? null
                : identifier(request.shopId(), "shopId");
        if ("MERCHANT".equals(source) && requestedShopId == null
                || "ADMIN".equals(source) && requestedShopId != null) {
            throw BusinessException.badRequest("INVALID_MANAGED_REFUND_SCOPE",
                    "退款来源与门店范围不匹配");
        }
        List<String> rawVoucherIds = request.voucherIds();
        List<Long> activeIds = distinctActiveIds(request.activeVoucherIds());
        List<String> fingerprintIds = rawVoucherIds.stream().distinct()
                .sorted(Comparator.nullsFirst(String::compareTo)).toList();
        String fingerprint = sha256(refundId + "|" + source + "|" + applicantId + "|"
                + orderId + "|" + (requestedShopId == null ? "" : requestedShopId) + "|"
                + fingerprintIds.stream().map(String::valueOf)
                        .collect(Collectors.joining(",")) + "|" + join(activeIds));
        try {
            JsonNode result = commands.execute(caller, COMMAND, idempotencyKey, fingerprint,
                    () -> json.valueToTree(reserveNew(refundId, source, orderId,
                            requestedShopId, rawVoucherIds, activeIds,
                            request.requestedAt())));
            return json.treeToValue(result, RefundReservationReceipt.class);
        } catch (JdbcCommandDeduplication.FingerprintConflict exception) {
            throw BusinessException.conflict("REFUND_RESERVATION_IDEMPOTENCY_CONFLICT",
                    "幂等键已用于不同管理退款预占请求");
        }
    }

    private RefundReservationReceipt reserveNew(long refundId, String source, long orderId,
            Long requestedShopId, List<String> rawVoucherIds, List<Long> activeIds,
            LocalDateTime requestedAt) {
        TradeManagedRefundRepository.Order order = refunds.lockOrder(orderId);
        if (order == null || !"PAID".equals(order.status())) {
            throw BusinessException.conflict("REFUND_ORDER_NOT_ELIGIBLE", "订单当前不可退款");
        }
        if (order.shopId() == null || order.shopId() < 1) {
            throw BusinessException.conflict("REFUND_ORDER_FACT_INVALID", "订单退款事实不完整");
        }
        if ("MERCHANT".equals(source) && !order.shopId().equals(requestedShopId)) {
            throw BusinessException.notFound("REFUND_NOT_FOUND", "订单不属于当前门店");
        }
        List<Long> voucherIds = voucherIds(rawVoucherIds);
        if (!new HashSet<>(voucherIds).containsAll(activeIds)) {
            throw BusinessException.badRequest("INVALID_ACTIVE_REFUND_VOUCHERS",
                    "活动退款券事实无效");
        }
        Set<Long> activeSet = Set.copyOf(activeIds);
        Map<Long, TradeManagedRefundRepository.Voucher> byId = new HashMap<>();
        for (long voucherId : voucherIds.stream().sorted().toList()) {
            byId.put(voucherId, refunds.lockVoucher(voucherId));
        }
        boolean requiresReview = false;
        for (long voucherId : voucherIds) {
            TradeManagedRefundRepository.Voucher voucher = byId.get(voucherId);
            if (voucher == null || voucher.orderId() != orderId
                    || voucher.userId() != order.userId()
                    || voucher.shopId() != order.shopId()) {
                throw BusinessException.conflict("VOUCHER_REFUND_NOT_ALLOWED", "存在不可退款的券");
            }
            if (!"UNUSED".equals(voucher.status()) && !"USED".equals(voucher.status())) {
                throw BusinessException.conflict("VOUCHER_REFUND_NOT_ALLOWED", "券当前状态不可退款");
            }
            if (activeSet.contains(voucherId)) {
                throw BusinessException.conflict("VOUCHER_REFUND_NOT_ALLOWED", "该券已有退款记录");
            }
            requiresReview |= "USED".equals(voucher.status());
        }
        Map<Long, ProductOrderPresentation> products = currentProducts(byId, voucherIds);
        for (long voucherId : voucherIds) {
            TradeManagedRefundRepository.Voucher voucher = byId.get(voucherId);
            ProductOrderPresentation product = products.get(voucher.productId());
            if (product == null) {
                throw BusinessException.conflict("VOUCHER_REFUND_NOT_ALLOWED", "退款商品不存在");
            }
            if (product.refundAnytime() == null || product.refundExpired() == null) {
                throw new BusinessException(503, "PRODUCT_AUTHORITY_UNAVAILABLE", "商品服务暂不可用");
            }
            boolean expired = voucher.expireTime() != null
                    && !voucher.expireTime().isAfter(requestedAt);
            if (!(expired ? product.refundExpired() : product.refundAnytime())) {
                throw BusinessException.conflict("VOUCHER_REFUND_NOT_ALLOWED",
                        "商品规则不支持退款");
            }
        }
        Map<Long, TradeManagedRefundRepository.Redemption> redemptions =
                refunds.findLatestSuccessfulRedemptions(voucherIds);
        var items = new ArrayList<RefundVoucherSnapshot>();
        long mainAmount = 0L;
        for (long voucherId : voucherIds) {
            TradeManagedRefundRepository.Voucher voucher = byId.get(voucherId);
            long allocated = allocated(order, voucher);
            mainAmount = Math.addExact(mainAmount, allocated);
            long refundable = voucher.customerPaidAmount() == null
                    ? allocated : voucher.customerPaidAmount();
            TradeManagedRefundRepository.Redemption redemption = redemptions.get(voucherId);
            items.add(new RefundVoucherSnapshot(Long.toString(voucherId), voucher.sequenceNo(),
                    redemption != null, zero(voucher.saleAmount()),
                    zero(voucher.customerPaidAmount()), zero(voucher.platformDiscountAmount()),
                    zero(voucher.merchantSubsidyAmount()),
                    redemption == null ? 0L : redemption.serviceFeeAmount(), refundable,
                    redemption == null ? 0L : redemption.estimatedIncomeAmount(),
                    redemption == null ? 0L : redemption.serviceFeeAmount()));
        }
        LocalDateTime now = requestedAt.truncatedTo(ChronoUnit.SECONDS);
        for (long voucherId : voucherIds.stream().sorted().toList()) {
            if (refunds.markRefunding(voucherId, now) != 1) {
                throw BusinessException.conflict("VOUCHER_REFUND_STATE_CONFLICT", "用户券状态已变化");
            }
        }
        if (refunds.markOrderRefunding(orderId, requiresReview, now) != 1) {
            throw BusinessException.conflict("REFUND_ORDER_NOT_ELIGIBLE", "订单当前不可退款");
        }
        return new RefundReservationReceipt(Long.toString(refundId), Long.toString(orderId),
                Long.toString(order.userId()), Long.toString(order.shopId()), order.productTitle(),
                mainAmount, requiresReview ? "PENDING_REVIEW" : "AUTO_APPROVED",
                List.copyOf(items));
    }

    private Map<Long, ProductOrderPresentation> currentProducts(
            Map<Long, TradeManagedRefundRepository.Voucher> vouchers, List<Long> order) {
        List<Long> ids = order.stream().map(vouchers::get)
                .map(TradeManagedRefundRepository.Voucher::productId).distinct().toList();
        Map<Long, ProductOrderPresentation> result = new HashMap<>();
        for (int start = 0; start < ids.size(); start += 100) {
            result.putAll(authorities.orderPresentations(
                    ids.subList(start, Math.min(start + 100, ids.size()))));
        }
        return Map.copyOf(result);
    }

    private long allocated(TradeManagedRefundRepository.Order order,
            TradeManagedRefundRepository.Voucher voucher) {
        long total = zero(order.payAmount());
        int quantity = Math.max(1, order.quantity() == null ? 1 : order.quantity());
        long amount = total / quantity;
        if (voucher.sequenceNo() != null && voucher.sequenceNo() == quantity) {
            amount = Math.addExact(amount, total % quantity);
        }
        return amount;
    }

    private List<Long> voucherIds(List<String> values) {
        var result = new LinkedHashSet<Long>();
        for (String value : values) {
            try {
                result.add(identifier(value, "voucherId"));
            } catch (BusinessException exception) {
                throw BusinessException.conflict("VOUCHER_REFUND_NOT_ALLOWED", "存在不可退款的券");
            }
        }
        return List.copyOf(result);
    }

    private List<Long> distinctActiveIds(List<String> values) {
        List<Long> active = values.stream().map(value -> identifier(value, "activeVoucherId"))
                .toList();
        if (new HashSet<>(active).size() != active.size()) {
            throw BusinessException.badRequest("INVALID_ACTIVE_REFUND_VOUCHERS",
                    "活动退款券事实无效");
        }
        return active.stream().sorted().toList();
    }

    private void requireGlobalTransaction() {
        if (RootContext.getXID() == null) {
            throw BusinessException.conflict("REFUND_GLOBAL_TRANSACTION_REQUIRED",
                    "管理退款券预占必须在全局事务中提交");
        }
    }

    private String source(String value) {
        if (!"MERCHANT".equals(value) && !"ADMIN".equals(value)) {
            throw BusinessException.badRequest("INVALID_REFUND_SOURCE", "退款来源无效");
        }
        return value;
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

    private long zero(Long value) { return value == null ? 0L : value; }
    private String join(List<Long> values) {
        return values.stream().map(String::valueOf).collect(Collectors.joining(","));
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
