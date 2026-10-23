package com.roamly.product;

import com.ray.entity.VoucherProduct;
import com.ray.exception.BusinessException;
import com.ray.mapper.VoucherProductMapper;
import com.roamly.api.product.ProductPurchaseSnapshot;
import com.roamly.api.product.ProductQuantityCommand;
import com.roamly.api.product.ProductQuantityReceipt;
import com.roamly.infrastructure.event.JdbcCommandDeduplication;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;

/** 向trade提供商品购买快照以及库存、销量的唯一写入口。 */
@Service
public class ProductTradeAuthorityService {
    private final VoucherProductMapper products;
    private final JdbcCommandDeduplication commands;
    private final JsonMapper json;

    @Autowired
    public ProductTradeAuthorityService(VoucherProductMapper products, JdbcTemplate jdbc,
            PlatformTransactionManager transactions, JsonMapper json) {
        this(products, new JdbcCommandDeduplication(jdbc, transactions), json);
    }

    ProductTradeAuthorityService(VoucherProductMapper products,
            JdbcCommandDeduplication commands, JsonMapper json) {
        this.products = products;
        this.commands = commands;
        this.json = json;
    }

    public ProductPurchaseSnapshot snapshot(Long productId) {
        return toSnapshot(require(productId));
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
            return receipt(productId, command.quantity());
        });
    }

    public ProductQuantityReceipt restore(String caller, String key, Long productId,
            ProductQuantityCommand command) {
        return execute(caller, "PRODUCT_STOCK_RESTORE", key, productId, command, () -> {
            if (products.restoreStock(productId, command.quantity()) != 1) {
                throw BusinessException.notFound("VOUCHER_PRODUCT_NOT_FOUND", "团购商品不存在");
            }
            return receipt(productId, command.quantity());
        });
    }

    public ProductQuantityReceipt confirmSold(String caller, String key, Long productId,
            ProductQuantityCommand command) {
        return execute(caller, "PRODUCT_SOLD_CONFIRM", key, productId, command, () -> {
            if (products.confirmSold(productId, command.quantity()) != 1) {
                throw BusinessException.notFound("VOUCHER_PRODUCT_NOT_FOUND", "团购商品不存在");
            }
            return receipt(productId, command.quantity());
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

    private ProductQuantityReceipt receipt(Long productId, Integer quantity) {
        VoucherProduct product = require(productId);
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
                product.getValidEndTime(), product.getValidDays(), product.getVersion());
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
