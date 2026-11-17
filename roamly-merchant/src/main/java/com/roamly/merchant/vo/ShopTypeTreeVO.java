package com.roamly.merchant.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

@Schema(description = "门店一级分类及其直接子分类")
public record ShopTypeTreeVO(String id, String name, String icon, List<ShopTypeVO> children) {}
