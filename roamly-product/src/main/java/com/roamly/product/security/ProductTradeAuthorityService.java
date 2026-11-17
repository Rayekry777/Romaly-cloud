package com.roamly.product.security;

import com.roamly.product.event.ProductAuditEventStore;

import com.roamly.product.entity.VoucherProduct;
import com.roamly.product.exception.BusinessException;
import com.roamly.product.mapper.VoucherProductMapper;
import com.roamly.api.product.ProductPurchaseSnapshot;
import com.roamly.api.product.ProductRedemptionSnapshot;
import com.roamly.api.product.ProductQuantityCommand;
import com.roamly.api.product.ProductQuantityReceipt;
import com.roamly.infrastructure.event.JdbcCommandDeduplication;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.apache.seata.core.context.RootContext;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;
import com.roamly.product.enums.VoucherProductType;
import com.roamly.product.utils.converter.VoucherProductPresentation;
import java.util.Locale;

/** 向trade提供商品购买快照以及库存、销量的唯一写入口。 */
@Service
public class ProductTradeAuthorityService {
    /** 每次最多读取100个指定商品；不限制审核或上下架状态。 */
    public java.util.List<com.roamly.api.product.ProductOrderPresentation> orderPresentations(String value) {
        if (value == null || !value.matches("[1-9][0-9]*(?:-[1-9][0-9]*){0,99}")) {
            throw BusinessException.badRequest("INVALID_PRODUCT_IDS", "商品ID列表无效");
        }
        java.util.Set<Long> ids = new java.util.LinkedHashSet<>();
        try {
            for (String id : value.split("-")) ids.add(Long.valueOf(id));
        } catch (NumberFormatException exception) {
            throw BusinessException.badRequest("INVALID_PRODUCT_IDS", "商品ID列表无效");
        }
        return products.selectList(new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<VoucherProduct>()
                .in("id", ids).orderByAsc("id")).stream().map(product -> {
                    String type = product.getProductType();
                    String label = type;
                    if (type != null) {
                        try { label = VoucherProductType.valueOf(type).label(); }
                        catch (IllegalArgumentException ignored) { /* 保留历史未知券型原文。 */ }
                    }
                    String cover = product.getCoverMediaId() == null ? null
                            : "/v1/voucher-products/" + product.getId() + "/media/" + product.getCoverMediaId() + "/content";
                    return new com.roamly.api.product.ProductOrderPresentation(
                            product.getId().toString(), type, label, cover, product.getTitle(),
                            product.getRefundAnytime(), product.getRefundExpired());
                }).toList();
    }

    private final VoucherProductMapper products;
    private final JdbcCommandDeduplication commands;
    private final JsonMapper json;
    private final ProductAuditEventStore events;

    @Autowired
    public ProductTradeAuthorityService(VoucherProductMapper products, JdbcTemplate jdbc,
            PlatformTransactionManager transactions, JsonMapper json, ProductAuditEventStore events) {
        this(products, new JdbcCommandDeduplication(jdbc, transactions), json, events);
    }

    ProductTradeAuthorityService(VoucherProductMapper products,
            JdbcCommandDeduplication commands, JsonMapper json, ProductAuditEventStore events) {
        this.products = products;
        this.commands = commands;
        this.json = json;
        this.events = events;
    }

    public ProductPurchaseSnapshot snapshot(Long productId) {
        return toSnapshot(require(productId));
    }

    /** 读取订单详情当前商品摘要，不按审核、销售、删除标记或库存过滤。 */
    public com.roamly.api.product.ProductOrderSummary orderSummary(Long productId) {
        VoucherProduct product = require(productId);
        return new com.roamly.api.product.ProductOrderSummary(product.getId().toString(),
                product.getShopId() == null ? null : product.getShopId().toString(),
                product.getTitle(), product.getSubTitle(), product.getPriceAmount(), product.getMarketAmount(),
                product.getAvailableStock(), product.getSoldCount(), product.getPurchaseLimit(),
                product.getProductType(), product.getSaleStatus(), product.getSaleBeginTime(), product.getSaleEndTime(),
                product.getCoverMediaId() == null ? null : "/v1/voucher-products/" + productId
                        + "/media/" + product.getCoverMediaId() + "/content",
                VoucherProductPresentation.validityText(product), VoucherProductPresentation.usageRules(product),
                productTypeLabel(product.getProductType()));
    }

    private String productTypeLabel(String type) {
        if (type == null) return null;
        try { return VoucherProductType.valueOf(type).label(); }
        catch (IllegalArgumentException ignored) { return type; }
    }

    /** 读取已发券核销所需展示事实，不以当前上下架或库存状态判断履约资格。 */
    public ProductRedemptionSnapshot redemptionSnapshot(Long productId) {
        VoucherProduct product = require(productId);
        VoucherProductType type = product.getProductType() == null
                ? null : VoucherProductType.valueOf(product.getProductType());
        return new ProductRedemptionSnapshot(product.getId().toString(), product.getShopId().toString(),
                product.getTitle(), type == null ? null : type.name(), type == null ? null : type.label(),
                benefitText(product, type), VoucherProductPresentation.validityText(product),
                VoucherProductPresentation.usageRules(product),
                product.getCoverMediaId() == null ? null : product.getCoverMediaId().toString());
    }

    public ProductQuantityReceipt reserve(String caller, String key, Long productId,
            ProductQuantityCommand command) {
        return execute(caller, "PRODUCT_STOCK_RESERVE", key, productId, command, () -> {
            if (products.reserveStock(productId, command.quantity(), command.expectedVersion()) != 1) {
                if (products.findTradeSnapshot(productId) == null) {
                    throw BusinessException.notFound("VOUCHER_PRODUCT_NOT_FOUND", "团购商品不存在");
                }
                throw new BusinessException(409, "VOUCHER_OUT_OF_STOCK", "商品库存不足或当前不可购买");
            }
            return receiptAndPublish(productId, command.quantity());
        });
    }

    public ProductQuantityReceipt restore(String caller, String key, Long productId,
            ProductQuantityCommand command) {
        return execute(caller, "PRODUCT_STOCK_RESTORE", key, productId, command, () -> {
            if (products.restoreStock(productId, command.quantity()) != 1) {
                throw BusinessException.notFound("VOUCHER_PRODUCT_NOT_FOUND", "团购商品不存在");
            }
            return receiptAndPublish(productId, command.quantity());
        });
    }

    public ProductQuantityReceipt confirmSold(String caller, String key, Long productId,
            ProductQuantityCommand command) {
        return execute(caller, "PRODUCT_SOLD_CONFIRM", key, productId, command, () -> {
            if (products.confirmSold(productId, command.quantity()) != 1) {
                throw BusinessException.notFound("VOUCHER_PRODUCT_NOT_FOUND", "团购商品不存在");
            }
            return receiptAndPublish(productId, command.quantity());
        });
    }

    private ProductQuantityReceipt execute(String caller, String type, String key, Long productId,
            ProductQuantityCommand command, java.util.function.Supplier<ProductQuantityReceipt> action) {
        try {
            String fingerprint = sha256(productId + "|" + command.quantity() + "|"
                    + (command.expectedVersion() == null ? "" : command.expectedVersion()));
            var result = commands.execute(caller, type, key, fingerprint,
                    () -> json.valueToTree(action.get()));
            return json.treeToValue(result, ProductQuantityReceipt.class);
        } catch (JdbcCommandDeduplication.FingerprintConflict exception) {
            throw new BusinessException(409, "PRODUCT_COMMAND_IDEMPOTENCY_CONFLICT",
                    "幂等键已用于不同商品命令");
        }
    }

    private ProductQuantityReceipt receiptAndPublish(Long productId, Integer quantity) {
        VoucherProduct product = require(productId);
        events.appendDiscoveryChanged(product, null, RootContext.getXID());
        return new ProductQuantityReceipt(productId.toString(), quantity, product.getAvailableStock(),
                product.getSoldCount(), product.getSaleStatus(), product.getVersion());
    }

    private VoucherProduct require(Long productId) {
        VoucherProduct product = products.findTradeSnapshot(productId);
        if (product == null) throw BusinessException.notFound("VOUCHER_PRODUCT_NOT_FOUND", "团购商品不存在");
        return product;
    }

    private ProductPurchaseSnapshot toSnapshot(VoucherProduct product) {
        return new ProductPurchaseSnapshot(product.getId().toString(), product.getShopId().toString(),
                product.getProductType(), product.getTitle(),
                product.getCoverMediaId() == null ? null : product.getCoverMediaId().toString(),
                product.getPriceAmount(),
                product.getMerchantSubsidyAmount(), product.getPlatformDiscountAmount(),
                product.getTotalUseCount(), product.getPurchaseLimit(), product.getAvailableStock(),
                product.getReviewStatus(), product.getSaleStatus(), product.getSaleBeginTime(),
                product.getSaleEndTime(), product.getValidityType(), product.getValidBeginTime(),
                product.getValidEndTime(), product.getValidDays(), product.getRefundAnytime(),
                product.getRefundExpired(), product.getVersion());
    }

    private String benefitText(VoucherProduct product, VoucherProductType type) {
        if (type == null) return null;
        return switch (type) {
            case CASH -> "面值 " + yuan(product.getFaceValueAmount()) + " 元"
                    + (product.getMinimumSpendAmount() == null ? ""
                    : "，最低消费 " + yuan(product.getMinimumSpendAmount()) + " 元");
            case DISCOUNT -> "到店核销";
            case MULTI_USE -> "共 " + (product.getTotalUseCount() == null ? 1 : product.getTotalUseCount()) + " 次";
            case PACKAGE -> "按套餐明细使用";
        };
    }

    private String yuan(Long amount) {
        return amount == null ? "0.00" : String.format(Locale.ROOT, "%.2f", amount / 100.0);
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
