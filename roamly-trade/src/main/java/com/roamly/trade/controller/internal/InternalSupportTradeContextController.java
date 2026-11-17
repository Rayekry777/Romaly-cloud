package com.roamly.trade.controller.internal;

import com.roamly.trade.service.SupportTradeContextService;

import com.roamly.api.support.MerchantSupportTradeContextQuery;
import com.roamly.api.support.SupportTradeContext;
import com.roamly.api.support.SupportTradeContextQuery;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 仅向受信support开放消费者交易关联上下文。 */
@Validated
@RestController
@RequestMapping("/internal/v1/support")
@SecurityRequirement(name = "ServiceIdentity")
@Tag(name = "内部客服交易上下文")
public class InternalSupportTradeContextController {
    private final SupportTradeContextService service;

    public InternalSupportTradeContextController(SupportTradeContextService service) {
        this.service = service;
    }

    /** 校验消费者关联的订单、券与核销记录归属。 */
    @PostMapping("/consumer-trade-context")
    @Operation(summary = "查询客服建单交易上下文", operationId = "resolveSupportTradeContext")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "归属校验通过"),
        @ApiResponse(responseCode = "400", description = "ID格式错误"),
        @ApiResponse(responseCode = "401", description = "服务身份无效或请求重放"),
        @ApiResponse(responseCode = "403", description = "调用范围不允许"),
        @ApiResponse(responseCode = "404", description = "关联资源不存在或不属于消费者"),
        @ApiResponse(responseCode = "503", description = "服务身份防重放存储不可用")
    })
    public SupportTradeContext resolve(
            @RequestAttribute("roamly.service.caller") String caller,
            @Valid @RequestBody SupportTradeContextQuery query) {
        return service.resolve(caller, query);
    }

    /** 校验商户门店关联的订单、券与核销记录归属。 */
    @PostMapping("/merchant-trade-context")
    @Operation(summary = "查询商户客服建单交易上下文",
            operationId = "resolveMerchantSupportTradeContext")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "归属校验通过"),
        @ApiResponse(responseCode = "400", description = "ID格式错误"),
        @ApiResponse(responseCode = "401", description = "服务身份无效或请求重放"),
        @ApiResponse(responseCode = "403", description = "调用范围不允许"),
        @ApiResponse(responseCode = "404", description = "关联资源不存在或不属于门店"),
        @ApiResponse(responseCode = "503", description = "服务身份防重放存储不可用")
    })
    public SupportTradeContext resolveMerchant(
            @RequestAttribute("roamly.service.caller") String caller,
            @Valid @RequestBody MerchantSupportTradeContextQuery query) {
        return service.resolveMerchant(caller, query);
    }
}
