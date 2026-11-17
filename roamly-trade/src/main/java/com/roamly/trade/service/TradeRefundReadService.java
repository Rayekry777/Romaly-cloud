package com.roamly.trade.service;

import com.roamly.trade.repository.TradeRefundReadRepository;
import com.roamly.trade.security.TradeAuthorityGateway;

import com.roamly.trade.exception.BusinessException;
import com.roamly.api.product.ProductOrderPresentation;
import com.roamly.api.trade.MerchantRefundCandidateSnapshot;
import com.roamly.api.trade.ConsumerRefundOrderResolution;
import com.roamly.api.trade.RefundOrderReference;
import com.roamly.api.trade.RefundVoucherCodeResolution;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/** 组装trade自有候选事实与product当前退款规则。 */
@Service
public class TradeRefundReadService {
    private final TradeRefundReadRepository repository;
    private final TradeAuthorityGateway authorities;

    public TradeRefundReadService(TradeRefundReadRepository repository,
            TradeAuthorityGateway authorities) {
        this.repository = repository;
        this.authorities = authorities;
    }

    /** 解析消费者自有券所属订单，不获取订单或券写锁。 */
    public ConsumerRefundOrderResolution resolveConsumerOrder(long userId, long voucherId) {
        Long orderId = repository.findConsumerVoucherOrder(userId, voucherId);
        if (orderId == null) {
            throw BusinessException.notFound("USER_VOUCHER_NOT_FOUND", "用户券不存在");
        }
        return new ConsumerRefundOrderResolution(Long.toString(orderId));
    }

    /** 订单ID优先，未命中时再以本店完整券码HMAC定位。 */
    public MerchantRefundCandidateSnapshot candidate(long shopId, long possibleOrderId,
            String codeHash) {
        TradeRefundReadRepository.Order order = possibleOrderId > 0
                ? repository.findOrder(shopId, possibleOrderId) : null;
        TradeRefundReadRepository.VoucherLocator matched = null;
        if (order == null) {
            matched = repository.findVoucher(shopId, codeHash);
            if (matched != null) order = repository.findOrder(shopId, matched.orderId());
        }
        if (order == null) {
            throw BusinessException.notFound("REFUND_CANDIDATE_NOT_FOUND", "未找到本店订单或券码");
        }
        List<TradeRefundReadRepository.Voucher> vouchers = repository.findVouchers(shopId, order.id());
        List<Long> productIds = vouchers.stream().map(TradeRefundReadRepository.Voucher::productId)
                .collect(java.util.stream.Collectors.collectingAndThen(
                        java.util.stream.Collectors.toCollection(LinkedHashSet::new), List::copyOf));
        Map<Long, ProductOrderPresentation> products = presentations(productIds);
        List<MerchantRefundCandidateSnapshot.Voucher> snapshots = vouchers.stream().map(voucher -> {
            ProductOrderPresentation product = products.get(voucher.productId());
            if (product != null && (product.refundAnytime() == null
                    || product.refundExpired() == null)) {
                throw productAuthorityUnavailable();
            }
            return new MerchantRefundCandidateSnapshot.Voucher(Long.toString(voucher.id()),
                    voucher.sequenceNo(), voucher.last4(), voucher.status(), voucher.expireTime(),
                    product != null, product == null ? null : product.refundAnytime(),
                    product == null ? null : product.refundExpired());
        }).toList();
        return new MerchantRefundCandidateSnapshot(Long.toString(order.id()), order.productTitle(),
                order.status(), order.quantity(), order.payAmount(),
                matched == null ? null : Long.toString(matched.id()), snapshots);
    }

    /** 批量组装存在订单的当前商品标题，商品缺失时标题为null。 */
    public List<RefundOrderReference> orderReferences(String value) {
        List<Long> ids = parseIds(value);
        List<TradeRefundReadRepository.OrderReference> orders = repository.findOrderReferences(ids);
        List<Long> productIds = orders.stream().map(TradeRefundReadRepository.OrderReference::productId)
                .collect(java.util.stream.Collectors.collectingAndThen(
                        java.util.stream.Collectors.toCollection(LinkedHashSet::new), List::copyOf));
        Map<Long, ProductOrderPresentation> products = presentations(productIds);
        return orders.stream().map(order -> {
            ProductOrderPresentation product = products.get(order.productId());
            if (product != null && (product.refundAnytime() == null
                    || product.refundExpired() == null)) {
                throw productAuthorityUnavailable();
            }
            return new RefundOrderReference(Long.toString(order.orderId()),
                    Long.toString(order.productId()), product == null ? null : product.title());
        }).toList();
    }

    private BusinessException productAuthorityUnavailable() {
        return new BusinessException(503, "PRODUCT_AUTHORITY_UNAVAILABLE", "商品服务暂不可用");
    }

    private Map<Long, ProductOrderPresentation> presentations(List<Long> productIds) {
        if (productIds.isEmpty()) return Map.of();
        Map<Long, ProductOrderPresentation> result = new LinkedHashMap<>();
        for (int start = 0; start < productIds.size(); start += 100) {
            List<Long> batch = productIds.subList(start, Math.min(start + 100, productIds.size()));
            Map<Long, ProductOrderPresentation> response = authorities.orderPresentations(batch);
            response.forEach((id, presentation) -> {
                if (result.putIfAbsent(id, presentation) != null) throw productAuthorityUnavailable();
            });
        }
        return Map.copyOf(result);
    }

    /** 仅返回指定门店下的券ID，不暴露完整券码。 */
    public RefundVoucherCodeResolution resolveVoucher(long shopId, String codeHash) {
        TradeRefundReadRepository.VoucherLocator voucher = repository.findVoucher(shopId, codeHash);
        return new RefundVoucherCodeResolution(voucher == null ? null : Long.toString(voucher.id()));
    }

    private List<Long> parseIds(String value) {
        if (value == null || !value.matches("[1-9][0-9]*(?:-[1-9][0-9]*){0,99}")) {
            throw BusinessException.badRequest("INVALID_ORDER_IDS", "订单ID列表无效");
        }
        try {
            return java.util.Arrays.stream(value.split("-")).map(Long::valueOf).distinct().toList();
        } catch (NumberFormatException exception) {
            throw BusinessException.badRequest("INVALID_ORDER_IDS", "订单ID列表无效");
        }
    }
}
