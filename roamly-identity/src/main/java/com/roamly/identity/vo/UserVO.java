package com.roamly.identity.vo;

import io.swagger.v3.oas.annotations.media.Schema;

/** 消费者公开摘要，ID通过HTTP序列化为字符串。 */
@Schema(description="用户摘要")
public record UserVO(
    @Schema(type = "string") String id,
    String nickName,
    String icon) {
}
