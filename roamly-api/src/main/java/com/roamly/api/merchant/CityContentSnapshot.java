package com.roamly.api.merchant;

import io.swagger.v3.oas.annotations.media.Schema;

/** content筛选使用的最小城市权威快照。 */
public record CityContentSnapshot(
        @Schema(maxLength = 16) String code) {
}
