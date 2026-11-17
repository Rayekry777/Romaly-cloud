package com.roamly.identity.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/** 本人内部城市偏好，不属于公开资料字段。 */
@Schema(description="内部城市偏好更新请求")
public record CityPreferenceUpdateDTO(
        @NotBlank @Pattern(regexp="^[A-Za-z0-9_-]{1,16}$")
        @Schema(requiredMode=Schema.RequiredMode.REQUIRED,pattern="^[A-Za-z0-9_-]{1,16}$",maxLength=16) String cityCode) {}
