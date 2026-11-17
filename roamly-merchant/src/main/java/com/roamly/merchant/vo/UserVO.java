package com.roamly.merchant.vo;

import io.swagger.v3.oas.annotations.media.Schema;

/** 点评展示使用的消费者最小摘要。 */
@Schema(name = "UserVO", description = "用户摘要")
public record UserVO(@Schema(type = "string") String id, String nickName, String icon) {}
