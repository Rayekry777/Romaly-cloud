package com.roamly.api.identity;

import io.swagger.v3.oas.annotations.media.Schema;

/** content发布位置判断所需的消费者最小资料。 */
@Schema(description = "内容发布所需的消费者资料")
public record ConsumerContentProfile(
        @Schema(type = "string", pattern = "^[1-9][0-9]*$", requiredMode = Schema.RequiredMode.REQUIRED)
        String id,
        @Schema(description = "当前城市编码") String currentCityCode) {}
