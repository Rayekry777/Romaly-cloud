package com.roamly.merchant.controller.internal;

import com.roamly.merchant.result.ErrorResult;
import com.roamly.merchant.service.MerchantAuthService;
import com.roamly.api.merchant.MerchantAuthority;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 服务身份和商户会话双重校验的最小权威查询。 */
@RestController
@RequestMapping("/internal/v1/merchants")
@Tag(name = "内部商户身份")
@ApiResponses({
    @ApiResponse(responseCode = "200", description = "商户权威会话", useReturnTypeSchema = true),
    @ApiResponse(responseCode = "401", description = "服务签名或商户会话无效", content = @Content(schema = @Schema(implementation = ErrorResult.class))),
    @ApiResponse(responseCode = "403", description = "服务无此能力权限", content = @Content(schema = @Schema(implementation = ErrorResult.class))),
    @ApiResponse(responseCode = "503", description = "身份依赖不可用", content = @Content(schema = @Schema(implementation = ErrorResult.class)))
})
public class InternalMerchantController {
    private final MerchantAuthService service;

    public InternalMerchantController(MerchantAuthService service) { this.service = service; }

    @GetMapping("/session")
    @Operation(summary = "校验当前商户会话", operationId = "InternalMerchantController_session")
    @SecurityRequirement(name = "ServiceIdentity")
    @SecurityRequirement(name = "BearerAuth")
    public MerchantAuthority session() { return service.currentAuthority(); }

    /** 仅trade经服务签名调用；先执行原商户经营门禁和订单读取权限。 */
    @GetMapping("/order-reader")
    @Operation(summary = "校验当前商户订单读取资格", operationId = "InternalMerchantController_orderReader")
    @SecurityRequirement(name = "ServiceIdentity")
    @SecurityRequirement(name = "BearerAuth")
    @ApiResponses({
        @ApiResponse(responseCode = "403", description = "账号、门店、激活或ORDER_READ拒绝", content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "409", description = "账号绑定门店缺失", content = @Content(schema = @Schema(implementation = ErrorResult.class)))})
    public MerchantAuthority orderReader() { return service.currentOrderReader(); }

    /** trade核销查询使用的经营资格，保留核销员对本店记录的读取能力。 */
    @GetMapping("/redemption-reader")
    @Operation(summary = "校验当前商户核销读取资格", operationId = "InternalMerchantController_redemptionReader")
    @SecurityRequirement(name = "ServiceIdentity")
    @SecurityRequirement(name = "BearerAuth")
    @ApiResponses({
        @ApiResponse(responseCode = "403", description = "账号、门店或激活状态拒绝", content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "409", description = "账号绑定门店缺失", content = @Content(schema = @Schema(implementation = ErrorResult.class)))})
    public MerchantAuthority redemptionReader() { return service.currentRedemptionReader(); }

    /** finance在MVC参数绑定前调用，只恢复原商户经营门禁顺序。 */
    @GetMapping("/after-sales-access")
    @Operation(summary = "校验商户售后经营门禁", operationId = "InternalMerchantController_afterSalesAccess")
    @SecurityRequirement(name = "ServiceIdentity")
    @SecurityRequirement(name = "BearerAuth")
    public MerchantAuthority afterSalesAccess() { return service.currentAfterSalesAccess(); }

    /** finance在参数绑定后调用，仅允许拥有AFTER_SALES_READ的角色。 */
    @GetMapping("/after-sales-reader")
    @Operation(summary = "校验商户售后读权限", operationId = "InternalMerchantController_afterSalesReader")
    @SecurityRequirement(name = "ServiceIdentity")
    @SecurityRequirement(name = "BearerAuth")
    public MerchantAuthority afterSalesReader() { return service.currentAfterSalesReader(); }

    /** finance在candidate参数绑定后调用，VERIFIER不可读取。 */
    @GetMapping("/after-sales-creator")
    @Operation(summary = "校验商户售后创建权限", operationId = "InternalMerchantController_afterSalesCreator")
    @SecurityRequirement(name = "ServiceIdentity")
    @SecurityRequirement(name = "BearerAuth")
    public MerchantAuthority afterSalesCreator() { return service.currentAfterSalesCreator(); }
}
