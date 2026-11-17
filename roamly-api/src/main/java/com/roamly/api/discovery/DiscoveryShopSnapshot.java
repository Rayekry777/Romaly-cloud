package com.roamly.api.discovery;

import java.time.LocalDateTime;

/** Merchant-owned shop facts required by the discovery display projection. */
public record DiscoveryShopSnapshot(long shopId, String name, long typeId, long categoryId,
        String categoryName, String typeName, String cityCode, String districtCode, String images,
        String area, String address, double longitude, double latitude, Long avgPrice, int sold,
        int comments, int score, String openHours, String status, long aggregateVersion,
        LocalDateTime occurredAt) {}
