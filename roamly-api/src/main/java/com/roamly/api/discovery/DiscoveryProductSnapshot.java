package com.roamly.api.discovery;

import java.time.LocalDateTime;

/** Product-owned sale facts required by the discovery display projection. */
public record DiscoveryProductSnapshot(long productId, long shopId, String title, String subTitle,
        String productType, Long priceAmount, Long marketAmount, Integer totalUseCount, int soldCount,
        int availableStock, String reviewStatus, String saleStatus, LocalDateTime saleBeginTime,
        LocalDateTime saleEndTime, long aggregateVersion, LocalDateTime occurredAt) {}
