package com.roamly.trade.service;

import com.roamly.trade.repository.ConsumerOrderQueryRepository;
import com.roamly.trade.security.TradeAuthorityGateway;

import com.roamly.trade.exception.BusinessException;
import com.roamly.trade.vo.ShopSummaryVO;
import com.roamly.trade.vo.UserVoucherVO;
import com.roamly.trade.vo.VoucherOrderDetailVO;
import com.roamly.trade.vo.VoucherOrderVO;
import com.roamly.trade.vo.VoucherProductVO;
import com.roamly.api.product.ProductOrderSummary;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;
import org.springframework.stereotype.Service;

/** 消费者订单详情只读trade历史，当前展示由各所有者签名提供。 */
@Service
public class ConsumerOrderDetailService {
    private final ConsumerOrderQueryRepository repository;
    private final TradeAuthorityGateway gateway;
    private final Clock clock;

    public ConsumerOrderDetailService(ConsumerOrderQueryRepository repository, TradeAuthorityGateway gateway, Clock clock) {
        this.repository = repository; this.gateway = gateway; this.clock = clock;
    }

    /** 先验证归属，发券存在性决定原paymentStatus，不读取支付表或修改券状态。 */
    public VoucherOrderDetailVO get(Long orderId) {
        Long userId = Long.valueOf(gateway.requireConsumer().id());
        var order = repository.find(orderId, userId);
        if (order == null) throw BusinessException.notFound("ORDER_NOT_FOUND", "订单不存在");
        Map<String, ProductOrderSummary> products = new HashMap<>();
        Map<String, ShopSummaryVO> shops = new HashMap<>();
        var product = product(order.productId(), products);
        var shop = shop(order.shopId(), shops);
        var vouchers = repository.vouchers(orderId).stream().map(voucher -> {
            var current = product(voucher.productId(), products);
            return new UserVoucherVO(voucher.id(), voucher.code(), voucher.orderId(), voucher.productId(),
                    current == null ? null : current.title(), shop(voucher.shopId(), shops), voucher.status(),
                    voucher.validFrom(), voucher.expireTime(), voucher.usedTime(), current == null ? null : current.usageRules());
        }).toList();
        var view = product == null ? null : new VoucherProductVO(product.id(), product.shopId(), product.title(),
                product.subtitle(), product.cover(), product.payAmount(), product.originalAmount(), product.stock(),
                product.soldCount(), product.perUserLimit(), product.productType(), product.status(),
                product.saleStartTime(), product.saleEndTime(), product.validityText(), product.usageRules());
        var historical = new VoucherOrderVO(order.id(), order.orderNo(), order.userId(), order.shopId(), order.productId(),
                order.productTitle(), order.quantity(), order.unitAmount(), order.totalAmount(), order.merchantSubsidyAmount(),
                order.platformDiscountAmount(), order.payAmount(), order.status(), order.createdTime(), order.paidTime(),
                order.cancelledTime(), order.expireTime(), product == null ? null : product.cover(),
                product == null ? null : product.productType(), product == null ? null : product.productTypeLabel(),
                order.orderSource(), order.dealChannel(), order.promoterRole(), order.promoterName(), order.contentAddress());
        return new VoucherOrderDetailVO(historical, view, shop, LocalDateTime.now(clock), order.expireTime(),
                vouchers.isEmpty() ? null : "SUCCEEDED", vouchers);
    }

    private ProductOrderSummary product(String id, Map<String, ProductOrderSummary> cache) {
        if (id == null) return null;
        if (!cache.containsKey(id)) cache.put(id, gateway.orderProduct(Long.valueOf(id)));
        return cache.get(id);
    }

    private ShopSummaryVO shop(String id, Map<String, ShopSummaryVO> cache) {
        if (id == null) return null;
        if (!cache.containsKey(id)) {
            var item = gateway.orderShop(Long.valueOf(id));
            cache.put(id, item == null ? null : new ShopSummaryVO(item.id(), item.name(), item.typeId(),
                    item.cover(), item.address(), item.score()));
        }
        return cache.get(id);
    }
}
