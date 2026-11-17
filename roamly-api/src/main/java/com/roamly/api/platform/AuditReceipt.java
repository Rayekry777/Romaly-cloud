package com.roamly.api.platform;

import io.swagger.v3.oas.annotations.media.Schema;

/** 幂等追加的最小回执，重复命令返回原记录ID。 */
public record AuditReceipt(@Schema(type="string",requiredMode=Schema.RequiredMode.REQUIRED,pattern="[1-9][0-9]*") String auditId) {}
