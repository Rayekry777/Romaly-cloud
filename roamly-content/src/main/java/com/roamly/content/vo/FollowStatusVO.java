package com.roamly.content.vo;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "关注状态")
public record FollowStatusVO(@Schema(description = "当前用户是否已关注目标用户") boolean following) {}
