package com.roamly.api.product;

import io.swagger.v3.oas.annotations.media.Schema;

/** product向trade提供的核销展示权威快照，不包含库存、销售状态或持券人事实。 */
@Schema(description = "核销商品展示快照")
public record ProductRedemptionSnapshot(
        String productId,
        String shopId,
        String title,
        String productType,
        String productTypeLabel,
        String benefitText,
        String validityText,
        String usageRules) {}
