package com.roamly.api.product;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.Objects;

/** 商品真实shop_id关联；不存在商品或没有关联时shopId为空，不推断商品可购状态。 */
@Schema(description = "商品真实适用门店")
public record ProductShopApplicability(
        @Schema(type = "string", requiredMode = Schema.RequiredMode.REQUIRED) String productId,
        @Schema(type = "string", nullable = true, description = "真实关联门店，未关联时为空") String shopId) {
    public ProductShopApplicability { Objects.requireNonNull(productId, "productId"); }
}
