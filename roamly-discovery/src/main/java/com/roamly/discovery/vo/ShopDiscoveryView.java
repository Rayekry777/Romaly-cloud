package com.roamly.discovery.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/** A shop card and at most two selected saleable vouchers. */
@Schema(name = "ShopDiscoveryVO", description = "店铺发现卡片，券摘要最多两条")
public record ShopDiscoveryView(ShopView shop, String categoryId, String categoryName, String typeName,
        long soldCount, long availableVoucherCount, List<ShopVoucherSummaryView> vouchers) {
    public ShopDiscoveryView {
        vouchers = List.copyOf(vouchers);
    }
}
