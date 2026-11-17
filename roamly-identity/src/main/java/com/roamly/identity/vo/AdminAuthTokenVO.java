package com.roamly.identity.vo;

import io.swagger.v3.oas.annotations.media.Schema;

/** 管理员登录结果。 */
@Schema(description = "管理员登录结果")
public record AdminAuthTokenVO(
    String token,
    @Schema(description = "令牌剩余有效期，单位秒") long expiresInSeconds,
    boolean forcePasswordChange) {}
