package com.roamly.trade.service;

import com.roamly.trade.mapper.VoucherOrderConfirmationMapper;
import com.roamly.trade.security.TradeAuthorityGateway;

import com.roamly.trade.exception.BusinessException;
import com.roamly.trade.vo.VoucherOrderConfirmationVO;
import com.roamly.api.product.ProductPurchaseSnapshot;
import java.time.Clock;
import java.time.LocalDateTime;
import org.springframework.stereotype.Service;

/** 编排订单确认所需会话、商品、门店和历史限购事实，不写数据或占用库存。 */
@Service
public class VoucherOrderConfirmationService {
    private final TradeAuthorityGateway authorities;
    private final VoucherOrderConfirmationMapper orders;
    private final Clock clock;

    public VoucherOrderConfirmationService(TradeAuthorityGateway authorities,
            VoucherOrderConfirmationMapper orders, Clock clock) {
        this.authorities = authorities;
        this.orders = orders;
        this.clock = clock;
    }

    /** 按单体规则计算购买范围、补贴、实付额和15分钟支付窗口。 */
    public VoucherOrderConfirmationVO confirm(Long productId, Integer requestedQuantity) {
        Long userId = parseUserId(authorities.requireConsumer().id());
        ProductPurchaseSnapshot product = authorities.product(productId);
        LocalDateTime now = LocalDateTime.now(clock);
        if (!purchasable(product, now)) throw unavailableProduct();
        authorities.requireActiveShop(product.shopId());

        int quantity = requestedQuantity == null ? 1 : requestedQuantity;
        int maxQuantity = maxQuantity(product);
        if (quantity < 1 || quantity > maxQuantity) {
            throw BusinessException.conflict("VOUCHER_PURCHASE_LIMIT_REACHED", "购买数量超出当前可购范围");
        }
        long alreadyPurchased = orders.sumActivePurchaseQuantity(userId, productId);
        if (product.purchaseLimit() != null && product.purchaseLimit() > 0
                && alreadyPurchased + quantity > product.purchaseLimit()) {
            throw BusinessException.conflict("VOUCHER_PURCHASE_LIMIT_REACHED", "超过每人限购数量");
        }
        long total = amount(product.priceAmount(), quantity);
        long merchantSubsidy = amount(orZero(product.merchantSubsidyAmount()), quantity);
        long platformDiscount = amount(orZero(product.platformDiscountAmount()), quantity);
        long payAmount = payable(total, merchantSubsidy, platformDiscount);
        return new VoucherOrderConfirmationVO(product.productId(), product.shopId(), product.title(),
                product.priceAmount(), quantity, 1, maxQuantity, total, merchantSubsidy,
                platformDiscount, payAmount, product.availableStock(), now, now.plusMinutes(15));
    }

    private boolean purchasable(ProductPurchaseSnapshot product, LocalDateTime now) {
        return product != null && "APPROVED".equals(product.reviewStatus())
                && "ON_SALE".equals(product.saleStatus())
                && product.availableStock() != null && product.availableStock() > 0
                && (product.saleBeginTime() == null || !now.isBefore(product.saleBeginTime()))
                && (product.saleEndTime() == null || !now.isAfter(product.saleEndTime()));
    }

    private int maxQuantity(ProductPurchaseSnapshot product) {
        int limit = product.purchaseLimit() == null || product.purchaseLimit() <= 0
                ? 99 : product.purchaseLimit();
        int stock = product.availableStock() == null ? 0 : product.availableStock();
        return Math.min(99, Math.min(limit, stock));
    }

    private long amount(Long unitAmount, int quantity) {
        if (unitAmount == null || unitAmount < 0) {
            throw BusinessException.conflict("VOUCHER_PRICE_CHANGED", "商品价格暂不可用");
        }
        try {
            return Math.multiplyExact(unitAmount, (long) quantity);
        } catch (ArithmeticException exception) {
            throw BusinessException.badRequest("ORDER_AMOUNT_INVALID", "订单金额超出允许范围");
        }
    }

    private long payable(long saleAmount, long merchantSubsidy, long platformDiscount) {
        if (merchantSubsidy < 0 || platformDiscount < 0
                || merchantSubsidy + platformDiscount > saleAmount) {
            throw BusinessException.badRequest("ORDER_DISCOUNT_INVALID", "商家补贴和平台优惠不能超过商品售价");
        }
        return saleAmount - merchantSubsidy - platformDiscount;
    }

    private Long parseUserId(String value) {
        try {
            long userId = Long.parseLong(value);
            if (userId <= 0) throw new NumberFormatException();
            return userId;
        } catch (NumberFormatException exception) {
            throw new BusinessException(503, "CONSUMER_AUTH_SERVICE_UNAVAILABLE", "消费者认证服务暂不可用");
        }
    }

    private long orZero(Long value) { return value == null ? 0L : value; }

    private BusinessException unavailableProduct() {
        return BusinessException.notFound("VOUCHER_PRODUCT_NOT_FOUND", "团购商品不存在或当前不可购买");
    }
}
