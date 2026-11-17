package com.roamly.finance.controller.internal;

import com.roamly.finance.service.FinanceSupportContextService;

import com.roamly.api.support.MerchantSupportRefundContextQuery;
import com.roamly.api.support.SupportRefundContext;
import com.roamly.api.support.SupportRefundContextQuery;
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

/** 仅向受信support开放消费者退款关联上下文。 */
@Validated
@RestController
@RequestMapping("/internal/v1/support")
@SecurityRequirement(name = "ServiceIdentity")
@Tag(name = "内部客服退款上下文")
public class InternalSupportRefundContextController {
    private final FinanceSupportContextService service;

    public InternalSupportRefundContextController(FinanceSupportContextService service) {
        this.service = service;
    }

    /** 校验消费者关联退款归属并返回其订单链路。 */
    @PostMapping("/consumer-refund-context")
    @Operation(summary = "查询客服建单退款上下文", operationId = "resolveSupportRefundContext")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "归属校验通过"),
        @ApiResponse(responseCode = "400", description = "ID格式错误"),
        @ApiResponse(responseCode = "401", description = "服务身份无效或请求重放"),
        @ApiResponse(responseCode = "403", description = "调用范围不允许"),
        @ApiResponse(responseCode = "404", description = "关联资源不存在或不属于消费者"),
        @ApiResponse(responseCode = "503", description = "服务身份防重放存储不可用")
    })
    public SupportRefundContext resolve(
            @RequestAttribute("roamly.service.caller") String caller,
            @Valid @RequestBody SupportRefundContextQuery query) {
        return service.resolve(caller, query);
    }

    /** 校验商户门店关联退款归属并返回其订单链路。 */
    @PostMapping("/merchant-refund-context")
    @Operation(summary = "查询商户客服建单退款上下文",
            operationId = "resolveMerchantSupportRefundContext")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "归属校验通过"),
        @ApiResponse(responseCode = "400", description = "ID格式错误"),
        @ApiResponse(responseCode = "401", description = "服务身份无效或请求重放"),
        @ApiResponse(responseCode = "403", description = "调用范围不允许"),
        @ApiResponse(responseCode = "404", description = "关联资源不存在或不属于门店"),
        @ApiResponse(responseCode = "503", description = "服务身份防重放存储不可用")
    })
    public SupportRefundContext resolveMerchant(
            @RequestAttribute("roamly.service.caller") String caller,
            @Valid @RequestBody MerchantSupportRefundContextQuery query) {
        return service.resolveMerchant(caller, query);
    }
}
