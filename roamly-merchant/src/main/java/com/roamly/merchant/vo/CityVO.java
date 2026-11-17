package com.roamly.merchant.vo;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "启用城市")
public record CityVO(String code, String name) {}
