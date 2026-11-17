package com.roamly.discovery.dto;

/** One shop card assembled entirely from the local committed projection. */
public record DiscoveryShopRow(long id, String name, long typeId, long categoryId, String categoryName,
        String typeName, String images, String area, String address, double longitude, double latitude,
        Long avgPrice, int sold, int comments, int score, String openHours, Double distance, long totalSold) {}
