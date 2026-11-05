package com.roamly.discovery;

/** A bounded hot/cheap voucher candidate from the local product projection. */
public record DiscoveryVoucherRow(long id, long shopId, String title, String productType, Long priceAmount,
        Long marketAmount, Integer totalUseCount, Integer soldCount, long availableCount,
        boolean keywordMatched) {}
