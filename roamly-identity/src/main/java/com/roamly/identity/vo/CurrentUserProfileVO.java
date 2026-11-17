package com.roamly.identity.vo;

import com.roamly.identity.enums.UserGender;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDate;
import java.time.LocalDateTime;

/** 当前消费者私有资料，不包含跨服务媒体或地域数据。 */
@Schema(description = "本人个人资料")
public record CurrentUserProfileVO(
    @Schema(type = "string") String id,
    String nickName,
    String icon,
    String phone,
    UserGender gender,
    LocalDate birthday,
    boolean nicknameEditable,
    LocalDateTime nicknameEditableAt) {}
