package com.roamly.api.identity;

import io.swagger.v3.oas.annotations.media.Schema;

/** 身份域受控摘要，不包含手机号、密码、会话或跨域Entity。 */
@Schema(description="消费者最小摘要")
public record ConsumerSummary(
    @Schema(type="string",pattern="^[1-9][0-9]*$",requiredMode=Schema.RequiredMode.REQUIRED) String id,
    @Schema(description="昵称") String nickName,
    @Schema(description="头像相对路径") String icon) {}
