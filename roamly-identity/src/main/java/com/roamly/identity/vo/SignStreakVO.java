package com.roamly.identity.vo;

import io.swagger.v3.oas.annotations.media.Schema;

/** 当前自然月截至今日的连续签到天数。 */
@Schema(description="连续签到天数")
public record SignStreakVO(int days) {
}
