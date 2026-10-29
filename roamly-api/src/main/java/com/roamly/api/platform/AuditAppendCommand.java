package com.roamly.api.platform;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;

/** 已确定结果的审计事实；重试不得改变载荷，不包含登录凭据或业务Entity。 */
@Schema(description="生产服务已确定结果的审计追加命令，原因由生产端按原规则截断")
public record AuditAppendCommand(
    @NotNull @Pattern(regexp="ADMIN|MERCHANT")
    @Schema(requiredMode=Schema.RequiredMode.REQUIRED,allowableValues={"ADMIN","MERCHANT"}) String actorType,
    @Pattern(regexp="[1-9][0-9]{0,18}") @Schema(type="string",pattern="[1-9][0-9]{0,18}",description="正Long字符串；失败登录可为空") String actorId,
    @NotBlank @Size(max=64) @Schema(requiredMode=Schema.RequiredMode.REQUIRED,maxLength=64) String action,
    @NotNull @Pattern(regexp="ADMIN_USER|MERCHANT_APPLICATION|SHOP|VOUCHER_PRODUCT|CUSTOMER_SERVICE_TICKET|CUSTOMER_SERVICE_QUICK_REPLY")
    @Schema(requiredMode=Schema.RequiredMode.REQUIRED,
        allowableValues={"ADMIN_USER","MERCHANT_APPLICATION","SHOP","VOUCHER_PRODUCT","CUSTOMER_SERVICE_TICKET","CUSTOMER_SERVICE_QUICK_REPLY"}) String objectType,
    @Size(max=64) @Schema(maxLength=64) String objectId,
    @NotNull @Pattern(regexp="SUCCEEDED|FAILED") @Schema(requiredMode=Schema.RequiredMode.REQUIRED,allowableValues={"SUCCEEDED","FAILED"}) String result,
    @Size(max=500) @Schema(maxLength=500,description="安全说明，不包含密码、Token或原始敏感输入") String reason,
    @Size(max=64) @Schema(maxLength=64,description="原操作追踪ID，重试保持不变") String traceId) {
    @Override public String toString() { return "AuditAppendCommand[redacted]"; }
}
