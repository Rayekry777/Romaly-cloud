package com.roamly.content.vo;

import io.swagger.v3.oas.annotations.media.Schema;

/** Public consumer summary aligned with the monolith response. */
@Schema(description = "用户摘要")
public record UserVO(
        @Schema(type = "string", description = "消费者ID") String id,
        @Schema(description = "昵称") String nickName,
        @Schema(description = "头像相对路径") String icon) {}
