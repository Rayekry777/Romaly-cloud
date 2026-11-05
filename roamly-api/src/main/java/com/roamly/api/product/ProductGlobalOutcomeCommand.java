package com.roamly.api.product;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/** 全局事务协调者成功返回后，向product确认对应XID已提交。 */
@Schema(description = "商品分支全局事务提交确认")
public record ProductGlobalOutcomeCommand(
        @NotBlank
        @Pattern(regexp = "[A-Za-z0-9:._-]{1,128}")
        @Schema(description = "Seata全局事务XID")
        String xid) {}
