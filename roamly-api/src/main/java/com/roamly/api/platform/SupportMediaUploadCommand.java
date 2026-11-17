package com.roamly.api.platform;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** support上传客服私有图片时发送的最小对象命令。 */
@Schema(description = "客服私有图片上传命令")
public record SupportMediaUploadCommand(
        @NotBlank @Pattern(regexp = "[1-9][0-9]*") String ticketId,
        @NotBlank @Pattern(regexp = "[1-9][0-9]*") String attachmentId,
        @NotBlank @Size(max = 255) String originalFilename,
        @NotBlank @Size(max = 100) String contentType,
        @NotBlank @Size(max = 14_000_000) String contentBase64) {}
