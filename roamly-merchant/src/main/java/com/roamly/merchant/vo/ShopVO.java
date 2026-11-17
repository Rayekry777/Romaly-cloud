package com.roamly.merchant.vo;

import io.swagger.v3.oas.annotations.media.Schema;

/** 对外门店展示字段；金额继续采用元，评分继续采用十分制整数。 */
@Schema(description = "商户信息")
public record ShopVO(
        @Schema(type = "string", description = "商户ID") String id,
        @Schema(description = "商户名称") String name,
        @Schema(type = "string", description = "分类ID") String typeId,
        @Schema(description = "逗号分隔的图片地址") String images,
        @Schema(description = "商圈") String area,
        @Schema(description = "地址") String address,
        @Schema(description = "经度") Double longitude,
        @Schema(description = "纬度") Double latitude,
        @Schema(description = "人均消费，元") Long avgPrice,
        @Schema(description = "销量") Integer sold,
        @Schema(description = "点评数量") Integer comments,
        @Schema(description = "评分，实际评分乘10") Integer score,
        @Schema(description = "营业时间") String openHours,
        @Schema(description = "距离，米；未提供定位时为空") Double distance) {}
