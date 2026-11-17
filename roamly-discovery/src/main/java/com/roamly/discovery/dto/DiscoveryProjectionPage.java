package com.roamly.discovery.dto;

import java.util.List;
import java.util.Map;

/** One transactionally consistent projection snapshot. */
public record DiscoveryProjectionPage(List<DiscoveryShopRow> shops, long total,
        Map<Long, List<DiscoveryVoucherRow>> vouchersByShop) {}
