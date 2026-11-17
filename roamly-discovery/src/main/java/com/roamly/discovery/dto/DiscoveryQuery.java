package com.roamly.discovery.dto;

import java.time.LocalDateTime;

/** Fully validated query shared by projection count, page and voucher reads. */
public record DiscoveryQuery(String cityCode, long categoryId, Long typeId, String keyword, String sort,
        Double longitude, Double latitude, String districtCode, int offset, int size, LocalDateTime now) {}
