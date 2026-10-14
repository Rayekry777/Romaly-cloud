package com.roamly.merchant;

import com.ray.result.ErrorResult;
import com.ray.service.MerchantAuthService;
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
}
