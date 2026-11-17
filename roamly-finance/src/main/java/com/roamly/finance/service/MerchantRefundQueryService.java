package com.roamly.finance.service;

import com.roamly.finance.client.FinanceRefundReadTradeGateway;
import com.roamly.finance.exception.FinanceBusinessException;
import com.roamly.finance.repository.FinanceRefundRepository;
import com.roamly.finance.repository.MerchantRefundQueryRepository;
import com.roamly.finance.security.FinanceMerchantAfterSalesAuthority;

import com.roamly.finance.enums.MerchantAfterSaleStage;
import com.roamly.finance.result.PageResult;
import com.roamly.finance.vo.MerchantRefundCandidateVO;
import com.roamly.finance.vo.MerchantRefundCandidateVoucherVO;
import com.roamly.finance.vo.RefundTimelineEventVO;
import com.roamly.finance.vo.VoucherRefundVO;
import com.roamly.api.merchant.MerchantAuthority;
import com.roamly.api.trade.MerchantRefundCandidateSnapshot;
import com.roamly.api.trade.RefundOrderReference;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;

/** 组装商户售后列表、候选、详情和时间线，不修改任何业务事实。 */
@Service
public class MerchantRefundQueryService {
    private static final Set<String> STATUSES = Set.of(
            "REQUESTED", "PROCESSING", "SUCCEEDED", "FAILED", "REJECTED");
    private final FinanceMerchantAfterSalesAuthority authorities;
    private final FinanceRefundReadTradeGateway trade;
    private final MerchantRefundQueryRepository queries;
    private final FinanceRefundRepository refunds;
    private final FinanceRefundService views;
    private final Clock clock;

    public MerchantRefundQueryService(FinanceMerchantAfterSalesAuthority authorities,
            FinanceRefundReadTradeGateway trade, MerchantRefundQueryRepository queries,
            FinanceRefundRepository refunds, FinanceRefundService views, Clock clock) {
        this.authorities = authorities;
        this.trade = trade;
        this.queries = queries;
        this.refunds = refunds;
        this.views = views;
        this.clock = clock;
    }

    /** 按本店、聚合阶段与精确关键词分页查询售后。 */
    public PageResult<VoucherRefundVO> list(String status, MerchantAfterSaleStage stage,
            String keyword, int page, int size) {
        long shopId = shopId(authorities.reader());
        if (page < 1 || size < 1 || size > 100) {
            throw FinanceBusinessException.badRequest("INVALID_PAGE", "page 必须大于等于1，size 必须在1到100之间");
        }
        if (status != null && !status.isBlank() && stage != null) {
            throw FinanceBusinessException.badRequest("INVALID_REFUND_FILTER", "status 与 stage 不能同时使用");
        }
        List<String> filterStatuses = statuses(status, stage);
        boolean keywordApplied = keyword != null && !keyword.isBlank();
        Long possibleId = null;
        Long codeVoucherId = null;
        if (keywordApplied) {
            String normalized = normalizeKeyword(keyword);
            possibleId = positiveOrNull(normalized);
            codeVoucherId = trade.resolveVoucher(shopId, sha256(normalized));
        }
        var pageResult = queries.findPage(shopId, filterStatuses, keywordApplied,
                possibleId, codeVoucherId, page, size);
        List<Long> orderIds = pageResult.items().stream().map(FinanceRefundRepository.Refund::orderId)
                .distinct().toList();
        Map<Long, RefundOrderReference> references = trade.orderReferences(orderIds);
        Map<Long, String> providers = queries.findLatestPaymentProviders(orderIds);
        Map<Long, List<FinanceRefundRepository.Item>> items = refunds.findItemsByRefundIds(
                pageResult.items().stream().map(FinanceRefundRepository.Refund::id).toList());
        List<VoucherRefundVO> result = pageResult.items().stream().map(refund -> {
            RefundOrderReference reference = references.get(refund.orderId());
            return views.merchantView(refund, items.getOrDefault(refund.id(), List.of()),
                    reference == null ? null : reference.productTitle(), providers.get(refund.orderId()));
        }).toList();
        return new PageResult<>(result, page, size, pageResult.total());
    }

    /** 按订单号优先、完整券码其次返回本店逐券退款资格。 */
    public MerchantRefundCandidateVO candidate(String keyword) {
        long shopId = shopId(authorities.creator());
        String normalized = normalizeRequiredKeyword(keyword);
        Long possibleId = positiveOrNull(normalized);
        MerchantRefundCandidateSnapshot snapshot = trade.candidate(shopId,
                possibleId == null ? 0 : possibleId, sha256(normalized));
        long orderId = positive(snapshot.orderId());
        int quantity = snapshot.quantity() == null ? 1 : snapshot.quantity();
        int allocationDivisor = Math.max(1, quantity);
        long payAmount = snapshot.payAmount() == null ? 0L : snapshot.payAmount();
        Set<Long> active = queries.findActiveVoucherIds(orderId);
        List<MerchantRefundCandidateVoucherVO> vouchers = snapshot.vouchers().stream()
                .map(voucher -> candidateVoucher(
                        snapshot.status(), allocationDivisor, payAmount, voucher, active))
                .toList();
        boolean refundable = vouchers.stream().anyMatch(item -> Boolean.TRUE.equals(item.refundable()));
        String unavailable = refundable ? null : unavailable(snapshot.status(), vouchers);
        return new MerchantRefundCandidateVO(snapshot.orderId(), snapshot.orderId(),
                snapshot.productTitle(), snapshot.status(), quantity, snapshot.payAmount(),
                refundable, unavailable, snapshot.matchedVoucherId(), vouchers);
    }

    /** 查询当前门店可见的单条售后，跨店与不存在均404。 */
    public VoucherRefundVO get(long refundId) {
        long shopId = shopId(authorities.reader());
        FinanceRefundRepository.Refund refund = requireRefund(refundId, shopId);
        Map<Long, RefundOrderReference> reference = trade.orderReferences(List.of(refund.orderId()));
        String provider = queries.findLatestPaymentProviders(List.of(refund.orderId()))
                .get(refund.orderId());
        RefundOrderReference order = reference.get(refund.orderId());
        return views.merchantView(refund, refunds.findItems(refund.id()),
                order == null ? null : order.productTitle(), provider);
    }

    /** 查询当前门店可见的售后时间线。 */
    public List<RefundTimelineEventVO> timeline(long refundId) {
        long shopId = shopId(authorities.reader());
        return views.merchantTimeline(requireRefund(refundId, shopId));
    }

    private MerchantRefundCandidateVoucherVO candidateVoucher(String orderStatus, int quantity,
            long payAmount, MerchantRefundCandidateSnapshot.Voucher voucher, Set<Long> active) {
        long voucherId = positive(voucher.voucherId());
        String reason = eligibilityReason(orderStatus, voucher, active.contains(voucherId));
        int sequence = voucher.sequenceNo() == null ? 0 : voucher.sequenceNo();
        long amount = payAmount / quantity + (sequence == quantity ? payAmount % quantity : 0);
        return new MerchantRefundCandidateVoucherVO(voucher.voucherId(), voucher.sequenceNo(),
                voucher.voucherCodeLast4(), voucher.status(), amount, reason == null, reason);
    }

    private String eligibilityReason(String orderStatus, MerchantRefundCandidateSnapshot.Voucher voucher,
            boolean active) {
        if (!"PAID".equals(orderStatus)) return "订单当前不可退款";
        if (!"UNUSED".equals(voucher.status()) && !"USED".equals(voucher.status())) return "券当前状态不可退款";
        if (active) return "该券已有退款记录";
        if (!voucher.productExists()) return "退款商品不存在";
        boolean expired = voucher.expireTime() != null
                && !voucher.expireTime().isAfter(LocalDateTime.now(clock));
        boolean allowed = expired ? Boolean.TRUE.equals(voucher.refundExpired())
                : Boolean.TRUE.equals(voucher.refundAnytime());
        return allowed ? null : "商品规则不支持退款";
    }

    private String unavailable(String orderStatus, List<MerchantRefundCandidateVoucherVO> vouchers) {
        if (!"PAID".equals(orderStatus)) return "订单当前不可退款";
        if (vouchers.isEmpty()) return "订单暂无可退款券";
        return vouchers.getFirst().unavailableReason();
    }

    private List<String> statuses(String status, MerchantAfterSaleStage stage) {
        if (status != null && !status.isBlank()) {
            String normalized = status.toUpperCase(Locale.ROOT);
            if (!STATUSES.contains(normalized)) {
                throw FinanceBusinessException.badRequest("INVALID_STATUS", "退款状态无效");
            }
            return List.of(normalized);
        }
        if (stage == null) return List.of();
        return switch (stage) {
            case PENDING -> List.of("REQUESTED");
            case PROCESSING -> List.of("PROCESSING");
            case DECLINED -> List.of("REJECTED", "FAILED");
            case COMPLETED -> List.of("SUCCEEDED");
        };
    }

    private FinanceRefundRepository.Refund requireRefund(long refundId, long shopId) {
        FinanceRefundRepository.Refund refund = queries.findByShop(refundId, shopId);
        if (refund == null) throw FinanceBusinessException.notFound("REFUND_NOT_FOUND", "售后记录不存在");
        return refund;
    }

    private String normalizeRequiredKeyword(String keyword) {
        String normalized = keyword == null ? "" : keyword.trim();
        if (normalized.isEmpty() || normalized.length() > 64) {
            throw FinanceBusinessException.badRequest("INVALID_REFUND_KEYWORD", "请输入不超过64个字符的订单号或券码");
        }
        return normalized;
    }
    private String normalizeKeyword(String keyword) { return normalizeRequiredKeyword(keyword); }
    private long shopId(MerchantAuthority authority) {
        try { return positive(authority.shopId()); }
        catch (RuntimeException exception) {
            throw new FinanceBusinessException(503, "MERCHANT_AUTH_SERVICE_UNAVAILABLE", "商户认证服务暂不可用");
        }
    }
    private long positive(String value) {
        long parsed = Long.parseLong(value);
        if (parsed < 1) throw new NumberFormatException();
        return parsed;
    }
    private Long positiveOrNull(String value) {
        try { return positive(value); }
        catch (RuntimeException ignored) { return null; }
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
