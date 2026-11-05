package com.roamly.discovery;

import java.util.List;
import java.util.Map;

/** One transactionally consistent projection snapshot. */
public record DiscoveryProjectionPage(List<DiscoveryShopRow> shops, long total,
        Map<Long, List<DiscoveryVoucherRow>> vouchersByShop) {}
