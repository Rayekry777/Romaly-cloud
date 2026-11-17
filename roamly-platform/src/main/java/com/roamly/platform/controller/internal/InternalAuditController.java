package com.roamly.platform.controller.internal;

import com.roamly.platform.service.AuditAppendService;

import com.roamly.api.platform.AuditAppendCommand;
import com.roamly.api.platform.AuditReceipt;
import io.swagger.v3.oas.annotations.*;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

/** 内部审计命令入口；只接受已验证的服务身份，不接受用户Token授权。 */
@Slf4j
@RestController
@Tag(name="内部审计")
public class InternalAuditController {
    private final AuditAppendService service;
    public InternalAuditController(AuditAppendService service) { this.service=service; }

    @Parameters({
        @Parameter(name="X-Roamly-Caller",in=ParameterIn.HEADER,required=true,description="受信服务名称，由签名绑定"),
        @Parameter(name="X-Roamly-Request-Id",in=ParameterIn.HEADER,required=true,description="请求追踪标识"),
        @Parameter(name="traceparent",in=ParameterIn.HEADER,required=true,description="W3C追踪上下文，由签名绑定")
    })
    @Operation(operationId="InternalAuditController_append",summary="幂等追加受控审计事实",
        description="按调用方要求platform.audit.identity、platform.audit.merchant或platform.audit.support范围；首次和重复返回200及同一字符串auditId；仅本地短事务")
    @SecurityRequirement(name="ServiceIdentity")
    @PostMapping(value="/internal/v1/audit-logs",consumes="application/json",produces="application/json")
    public AuditReceipt append(@RequestAttribute("roamly.service.caller") String caller,
            @Parameter(required=true,description="稳定幂等键，8到128位ASCII字母数字或._:-",schema=@Schema(pattern="[A-Za-z0-9._:-]{8,128}",minLength=8,maxLength=128)) @RequestHeader("Idempotency-Key") String key,
            @Valid @RequestBody AuditAppendCommand command) {
        log.info("[审计接收] 追加请求，caller={}",caller);
        return service.append(caller,key,command);
    }
}
