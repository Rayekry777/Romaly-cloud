package com.roamly.trade.service;

import com.roamly.trade.repository.ConsumerOrderQueryRepository;
import com.roamly.trade.security.TradeAuthorityGateway;

import com.roamly.trade.exception.BusinessException;
import com.roamly.trade.result.PageResult;
import com.roamly.trade.vo.VoucherOrderVO;
import com.roamly.api.product.ProductOrderPresentation;
import java.util.*;
import org.springframework.stereotype.Service;

/** 按消费者归属读取历史订单，用权威当前券型筛选完整候选集合后分页。 */
@Service
public class ConsumerOrderQueryService {
    private static final Set<String> STATUSES = Set.of("PENDING_PAYMENT", "PAID", "CANCELED", "COMPLETED", "REFUNDING", "REFUNDED");
    private static final Set<String> TYPES = Set.of("PACKAGE", "CASH", "DISCOUNT", "MULTI_USE");
    private final TradeAuthorityGateway gateway;
    private final ConsumerOrderQueryRepository repository;
    public ConsumerOrderQueryService(TradeAuthorityGateway gateway, ConsumerOrderQueryRepository repository) {
        this.gateway = gateway; this.repository = repository;
    }

    /** 认证先于业务校验；售后聚合、金额与来源均保持单体口径。 */
    public PageResult<VoucherOrderVO> list(String status, String productType, int page, int size) {
        Long userId = Long.valueOf(gateway.requireConsumer().id());
        if (page < 1 || size < 1 || size > 100) throw BusinessException.badRequest("INVALID_PAGE", "page 必须大于等于1，size 必须在1到100之间");
        String state = normalize(status, STATUSES, "INVALID_STATUS", "订单状态无效");
        String type = normalize(productType, TYPES, "INVALID_PRODUCT_TYPE", "券型无效");
        List<Long> matching = null;
        Map<Long, ProductOrderPresentation> presentations = new HashMap<>();
        if (type != null) {
            matching = new ArrayList<>();
            long after = 0;
            while (true) {
                var candidates = repository.candidates(userId, state, after);
                if (candidates.isEmpty()) break;
                var snapshots = gateway.orderPresentations(candidates);
                for (Long id : candidates) {
                    var item = snapshots.get(id);
                    if (item != null && type.equals(item.productType())) {
                        matching.add(id); presentations.put(id, item);
                    }
                }
                after = candidates.getLast();
                if (candidates.size() < 100) break;
            }
        }
        var result = repository.list(userId, state, matching, page, size);
        if (type == null) {
            var ids = result.items().stream().map(VoucherOrderVO::productId).filter(Objects::nonNull)
                    .map(Long::valueOf).distinct().toList();
            if (!ids.isEmpty()) presentations.putAll(gateway.orderPresentations(ids));
        }
        var views = result.items().stream().map(order -> enrich(order,
                order.productId() == null ? null : presentations.get(Long.valueOf(order.productId())))).toList();
        return new PageResult<>(views, result.page(), result.size(), result.total());
    }
    private String normalize(String value, Set<String> allowed, String code, String message) {
        if (value == null || value.isBlank()) return null;
        String normalized = value.trim().toUpperCase(Locale.ROOT);
        if (!allowed.contains(normalized)) throw BusinessException.badRequest(code, message);
        return normalized;
    }
    private VoucherOrderVO enrich(VoucherOrderVO order, ProductOrderPresentation product) {
        return new VoucherOrderVO(order.id(), order.orderNo(), order.userId(), order.shopId(), order.productId(),
                order.productTitle(), order.quantity(), order.unitAmount(), order.totalAmount(),
                order.merchantSubsidyAmount(), order.platformDiscountAmount(), order.payAmount(), order.status(),
                order.createdTime(), order.paidTime(), order.cancelledTime(), order.expireTime(),
                product == null ? null : product.cover(), product == null ? null : product.productType(),
                product == null ? null : product.productTypeLabel(), order.orderSource(), order.dealChannel(),
                order.promoterRole(), order.promoterName(), order.contentAddress());
    }
}
