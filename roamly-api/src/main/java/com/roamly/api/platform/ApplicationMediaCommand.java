package com.roamly.api.platform;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;

/** 入驻申请引用的最小媒体命令；跨服务只传字符串ID和有序引用。 */
public record ApplicationMediaCommand(
        @Pattern(regexp = "[1-9]\\d*", message = "merchantAccountId必须是正整数字符串") String merchantAccountId,
        @Pattern(regexp = "[1-9]\\d*", message = "applicationId必须是正整数字符串") String applicationId,
        @Pattern(regexp = "[1-9]\\d*", message = "licenseMediaId必须是正整数字符串") String licenseMediaId,
        @Size(max = 9) List<@Pattern(regexp = "[1-9]\\d*", message = "galleryMediaIds必须是正整数字符串") String> galleryMediaIds) {
    public ApplicationMediaCommand {
        galleryMediaIds = galleryMediaIds == null ? List.of() : List.copyOf(galleryMediaIds);
    }
}
