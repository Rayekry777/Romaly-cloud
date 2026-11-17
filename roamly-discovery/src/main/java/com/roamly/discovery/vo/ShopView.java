package com.roamly.discovery.vo;

import io.swagger.v3.oas.annotations.media.Schema;

/** Public shop fields used by a discovery card. */
@Schema(name = "ShopVO", description = "商户信息")
public record ShopView(
        @Schema(type = "string", example = "1") String id,
        String name,
        @Schema(type = "string", example = "2") String typeId,
        String images,
        String area,
        String address,
        Double longitude,
        Double latitude,
        Long avgPrice,
        Integer sold,
        Integer comments,
        @Schema(minimum = "0", maximum = "50") Integer score,
        String openHours,
        Double distance) {}
