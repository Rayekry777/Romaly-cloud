package com.roamly.merchant.vo;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "门店分类")
public record ShopTypeVO(String id, String name, String icon, Integer sort, String parentId) {}
