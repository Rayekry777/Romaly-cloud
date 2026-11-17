package com.roamly.api.content;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.Objects;

/** content权威公开统计，不包含任何用户私密字段。 */
@Schema(description = "公开用户主页统计")
public record UserProfileCounts(
        @Schema(type = "string", requiredMode = Schema.RequiredMode.REQUIRED) String userId,
        @Schema(minimum = "0", requiredMode = Schema.RequiredMode.REQUIRED) Long followee,
        @Schema(minimum = "0", requiredMode = Schema.RequiredMode.REQUIRED) Long fans,
        @Schema(minimum = "0", requiredMode = Schema.RequiredMode.REQUIRED) Long postCount) {
    public UserProfileCounts {
        Objects.requireNonNull(userId, "userId");
        if (Long.parseLong(userId) < 1 || !userId.matches("[1-9][0-9]*")) throw new IllegalArgumentException("Invalid user ID");
        if (Objects.requireNonNull(followee, "followee") < 0 || Objects.requireNonNull(fans, "fans") < 0
                || Objects.requireNonNull(postCount, "postCount") < 0) throw new IllegalArgumentException("Invalid counts");
    }
}
