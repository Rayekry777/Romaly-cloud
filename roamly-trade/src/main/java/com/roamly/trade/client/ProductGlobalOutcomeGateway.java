package com.roamly.trade.client;

import com.roamly.api.product.ProductGlobalOutcomeCommand;
import com.roamly.clients.product.ProductTradeClient;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;
import org.apache.seata.core.context.RootContext;
import org.springframework.stereotype.Service;

/** 在发起方全局事务成功返回后，向product提供明确提交证据。 */
@Service
public class ProductGlobalOutcomeGateway {
    private final ProductTradeClient products;

    public ProductGlobalOutcomeGateway(ProductTradeClient products) {
        this.products = products;
    }

    /** 此调用不得加入原全局事务；重复确认由product按XID自然幂等。 */
    public void markCommitted(String xid) {
        if (xid == null || xid.isBlank()) return;
        if (RootContext.getXID() != null) {
            throw new IllegalStateException("Product global outcome must be confirmed after transaction completion");
        }
        products.confirmGlobalCommit("product-global-commit-" + sha256(xid),
                UUID.randomUUID().toString(), TradeStockGateway.traceparent(),
                new ProductGlobalOutcomeCommand(xid));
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
