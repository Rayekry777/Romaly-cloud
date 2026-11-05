package com.roamly.api.merchant;

import io.swagger.v3.oas.annotations.media.Schema;

/** identity内部偏好使用的最小启用城市回执。 */
@Schema(description = "启用城市回执")
public record EnabledCitySnapshot(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, pattern = "^[A-Za-z0-9_-]{1,16}$", maxLength = 16) String code) {
    public EnabledCitySnapshot {
        if (code == null || !code.matches("[A-Za-z0-9_-]{1,16}")) throw new IllegalArgumentException("Invalid city code");
    }
}
