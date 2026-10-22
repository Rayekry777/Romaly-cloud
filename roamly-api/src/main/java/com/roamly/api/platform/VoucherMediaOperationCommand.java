package com.roamly.api.platform;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** 提交、回滚或查询团购商品媒体操作的内部命令。 */
public record VoucherMediaOperationCommand(
        @NotBlank @Pattern(regexp = "^[1-9][0-9]*$") String productId,
        @NotBlank @Size(max = 128) String operationId) {}
