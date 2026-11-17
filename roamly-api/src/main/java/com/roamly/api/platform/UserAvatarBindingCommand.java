package com.roamly.api.platform;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;

/** 独立消费者头像操作的不可变引用，供准备、确认、取消及查询复核。 */
@Schema(description="消费者头像绑定操作")
public record UserAvatarBindingCommand(
        @NotBlank @Pattern(regexp="[0-9a-f-]{36}") String operationId,
        @NotBlank @Pattern(regexp="[1-9][0-9]*") @Schema(type="string") String ownerUserId,
        @NotBlank @Pattern(regexp="[1-9][0-9]*") @Schema(type="string") String mediaId,
        @Pattern(regexp="[1-9][0-9]*") @Schema(type="string",nullable=true) String previousMediaId) {}
